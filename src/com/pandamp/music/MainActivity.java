package com.pandamp.music;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.provider.DocumentsContract;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final String TAG = "StartupProf";
    /** 前台运行时的媒体库轮询间隔（SAF 元数据命中缓存后一次扫描约 0.2s） */
    private static final long PERIODIC_SCAN_MS = 2L * 60L * 1000L;
    /** MediaStore 变化通知的防抖延迟，避免批量导入时连续扫描 */
    private static final long CHANGE_DEBOUNCE_MS = 1500L;
    /** 从后台回到前台时，若距上次扫描不足该值则不重复扫描 */
    private static final long RECENT_SCAN_MS = 3000L;
    private static final int REQ_PERM = 1001;
    private static final int REQ_TREE = 2002;
    // 界面强调色：由当前封面主色派生，切歌时更新（默认蓝仅作冷启动兜底）
    static int BLUE = 0xFF3B99FC;

    static class Song {
        Uri uri; String title, artist, album; String albumArt; long duration;
        // 媒体库扩展字段（默认兼容旧构造）
        long id = 0, albumId = 0, dateAdded = 0;
        int year = 0;
        String folder = "", genre = "";
        String path = "", fileName = "", lrcUri = ""; // 歌词定位用：真实路径 / 文件名主名 / SAF 歌词文档
        boolean saf = false; // 来自 SAF 授权目录（非 MediaStore）
        Song(Uri u, String t, String a, String al, String art, long d) {
            uri=u; title=t; artist=a; album=al; albumArt=art; duration=d;
        }
    }

    public static String fmt(long ms) {
        int s = (int)(ms/1000);
        return String.format("%02d:%02d", s/60, s%60);
    }

    private final List<Song> songs = new ArrayList<>();
    private int current = -1;
    private MediaPlayer player;
    private boolean playing = false;
    /** 车机/方向盘媒体键：让系统把 MEDIA_* 按键路由到本应用 */
    private MediaSession mediaSession;
    private int loopMode = 0; // 0=全部循环 1=单曲循环 2=随机
    /** 随机模式下的播放历史栈（索引），用于「上一曲」按真实收听顺序回退 */
    private final java.util.ArrayList<Integer> shuffleHistory = new java.util.ArrayList<Integer>();

    private int W, H;
    private float dp;
    private RelativeLayout root;
    private ImageView blurBg, dimLayer;
    private CircleCoverView circleCover;
    private TextView timeText, songTitle, metaText;
    /** 主界面剩余时长（倒计时）显示开关：false=隐藏，改为 true 即可恢复，不删除原逻辑 */
    private static final boolean SHOW_COUNTDOWN = false;
    private LyricView lyricView;
    private AudioSpectrum spectrum; // 唱臂轴孔脉冲：真实 FFT 优先，静默降级伪频谱
    // 缓存歌词文本（含空串标记「确认无歌词」选项在下方按需）；读写跨线程，用并发容器
    private final java.util.Map<String, String> lrcCache = new java.util.concurrent.ConcurrentHashMap<String, String>();
    private ImageView btnPrev, btnPlay, btnNext, btnDown, btnLike, btnDislike;
    private RelativeLayout controlBar, pullMenu;
    private TextView menuLoop, menuList, menuLibrary;
    private int menuIconSz;
    private static final String[] LOOP_NAMES = {"全部循环", "单曲循环", "随机播放"};
    private static final int[] LOOP_ICONS = {
            R.drawable.ic_pulldown_loop_nomal,          // 全部循环：双箭头闭环
            R.drawable.ic_pulldown_singlecycle_nomal,   // 单曲循环：闭环 + 1
            R.drawable.ic_pulldown_playingorder_nomal   // 随机播放：交叉双箭头
    };
    // 抽屉与媒体库改为懒加载：冷启动不再构造两个隐藏的大 View 树（原 setData 约 750ms）
    private PlaylistDrawer drawer;
    private MediaLibraryView library;
    private List<Song> drawerPending;
    private List<Song> libraryPending;
    private int drawerPendingSel = -1;
    private boolean drawerPendingPlaying = false;
    private Integer drawerPendingBase = null;  // 抽屉懒加载未构造时暂存的封面主色
    private Integer libraryPendingBase = null; // 媒体库懒加载未构造时暂存的封面主色
    private LibraryStore store;
    private boolean menuOpen = false, drawerOpen = false, libraryOpen = false;

    // ============ v1.9.159：主界面横滑快进/快退 ============
    private static final long SEEK_FULL_SWIPE_MS = 60_000L; // 整屏宽度对应 60 秒
    private static final float SEEK_SLOP_DP = 24f;          // 小于该位移仍视为点击
    private SeekHudView seekHud;
    private boolean seekCandidate = false;   // 已按下，尚未判定方向
    private boolean seekDragging = false;    // 已进入横滑预览
    private float seekDownX, seekDownY;
    private int seekStartPos = 0, seekDuration = 0, seekTargetPos = 0;
    private long seekSettleUntil = 0L;       // 松手 seekTo 后的短暂静默期，避免唱片被旧进度拉回

    // 冷启动异步化状态
    private boolean playbackStarted = false;   // 用户或自动播放已真正发起过播放
    private boolean scanInFlight = false;
    private boolean pendingRescan = false;
    /** 清空媒体库后自增：让在途扫描结果过期，防止刚清空又被回填 */
    private volatile int libraryClearEpoch = 0;
    /** 用户主动扫描时显示的进度弹窗（后台定时/变化扫描不打扰用户） */
    private AlertDialog scanProgressDialog;
    private TextView scanProgressCount, scanProgressFolder;
    private ProgressBar scanProgressBar;
    private long scanProgressShowMs = 0;       // 弹窗显示时刻，保证最短展示时长
    private long lastScanProgressUiMs = 0;     // UI 刷新节流，避免每首歌都 post 到主线程
    private static final long SCAN_PROGRESS_MIN_MS = 700L; // 快速扫描时也让人看清，避免闪一下
    private long lastScanStartMs = 0;
    private int scanCount = 0;             // 每次启动扫描自增，用于丢弃过期的防抖请求
    private int changeScanBaseline = 0;
    private int playToken = 0;                 // 防止快速切歌时旧的 Prepared 回调覆盖新歌
    // MediaPlayer 的 reset/setDataSource 是同步 I/O（实测 content:// 一次 34~55ms），
    // 放到单线程串行执行，避免阻塞 UI 线程造成切歌顿感；pause/start 也走这里保证线程安全。
    private final java.util.concurrent.ExecutorService playerOps =
            java.util.concurrent.Executors.newSingleThreadExecutor(new java.util.concurrent.ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    return new Thread(r, "PlayerOps");
                }
            });
    private int visualToken = 0;               // 防止旧封面异步解码结果覆盖新歌

    // ============ 切歌时模糊背景渐亮：黑色遮罩 alpha 1.0→0，5 秒 ease-out ============
    private static final float BG_BRIGHT_START = 1.0f;
    private static final long BG_BRIGHT_MS = 5000L;
    private View bgBrightScrim;                // 盖在模糊背景+暗化层之上、其余控件之下的纯黑遮罩
    private Runnable bgBrightTick;
    private boolean bgBrightPending;           // 仅切歌置 true；冷启动首次填屏不渐亮

    private int playErrorStreak = 0;           // 连续不可播文件计数，避免媒体库脏数据导致死循环
    private int lastSavedPos = 0;              // 最近一次保存的播放进度，避免高频写盘
    private boolean pendingResumeSeek = false; // 本次启动是否需要恢复进度（在 onPrepared 后 seek）

    private final Handler handler = new Handler();
    private boolean observerRegistered = false;

    // ============ 交互界面空闲自动返回播放主界面 ============
    private static final long IDLE_BACK_MS = 10_000L;
    /** v1.9.147：媒体库无操作 60s 自动返回播放页；drawer/menu 仍维持 10s */
    private static final long IDLE_BACK_LIB_MS = 60_000L;
    private boolean userImporting = false; // 用户主动导入目录中（含 SAF 目录选择器），豁免空闲返回
    /** v1.9.147：媒体库纳入空闲返回（60s）；drawer/menu 仍 10s；播放主界面不触发 */
    private final Runnable idleBack = new Runnable() {
        @Override public void run() {
            if (isFinishing()) return;
            // 导入中（含进度弹窗最短展示的收尾）：顺延，不返回
            if (userImporting || (scanProgressDialog != null && scanProgressDialog.isShowing())) {
                handler.postDelayed(this, libraryOpen ? IDLE_BACK_LIB_MS : IDLE_BACK_MS);
                return;
            }
            if (!libraryOpen && !menuOpen && !drawerOpen) return;
            if (libraryOpen) closeLibrary();
            if (drawerOpen) closeDrawer();
            if (menuOpen) closeMenu();
        }
    };
    /** 重新排程空闲计时；媒体库 60s、drawer/menu 10s，导入中不排程。任何交互经 onUserInteraction 重置 */
    private void armIdleBack() {
        handler.removeCallbacks(idleBack);
        if (userImporting) return;
        if (libraryOpen) handler.postDelayed(idleBack, IDLE_BACK_LIB_MS);
        else if (menuOpen || drawerOpen) handler.postDelayed(idleBack, IDLE_BACK_MS);
    }
    private void disarmIdleBack() { handler.removeCallbacks(idleBack); }

    /** 前台定时刷新：覆盖 SAF 目录改动（SAF 没有可靠的变化通知） */
    private final Runnable periodicScan = new Runnable() {
        @Override public void run() {
            if (!isFinishing() && hasPermission()) startScan(false);
            handler.removeCallbacks(periodicScan);
            handler.postDelayed(this, PERIODIC_SCAN_MS);
        }
    };

    /** MediaStore 变化后的防抖扫描 */
    private final Runnable changeScan = new Runnable() {
        @Override public void run() {
            // 排队期间已有新扫描启动/完成，说明这次请求已过期
            if (scanCount != changeScanBaseline) return;
            if (!isFinishing() && hasPermission()) startScan(false);
        }
    };

    /** 系统媒体库（内置存储）变化观察者 */
    private final ContentObserver mediaObserver = new ContentObserver(handler) {
        @Override public void onChange(boolean selfChange) {
            scheduleChangeScan();
        }
    };

    // 上一曲/下一曲点击高亮反馈（蓝色 250ms 后恢复白色）
    private final Runnable restorePrevIcon = new Runnable() {
        @Override public void run() { btnPrev.setImageResource(R.drawable.ic_home_last_nomal); }
    };
    private final Runnable restoreNextIcon = new Runnable() {
        @Override public void run() { btnNext.setImageResource(R.drawable.ic_next_normal); }
    };

    /** 方向盘上一曲/下一曲：复用触摸点击同一套 focus 高亮，250ms 后恢复。onClick 保持原样不复用，避免改动现状。 */
    private void flashPrev() {
        btnPrev.setImageResource(R.drawable.ic_home_last_focus);
        handler.removeCallbacks(restorePrevIcon);
        handler.postDelayed(restorePrevIcon, 250);
    }
    private void flashNext() {
        btnNext.setImageResource(R.drawable.ic_next_focus);
        handler.removeCallbacks(restoreNextIcon);
        handler.postDelayed(restoreNextIcon, 250);
    }
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            // 只在真正播放时查询 MediaPlayer，避免 idle 状态下反复触发 native 错误日志
            if (player != null && playing && current >= 0) {
                int pos = 0, dur = 0;
                try { pos = player.getCurrentPosition(); dur = player.getDuration(); } catch (Exception ignored) {}
                // v1.9.159：手势预览期间由拖动接管唱片角度与歌词/时间；松手后留出短暂静默期等 seek 生效
                if (!seekDragging) {
                    if (dur > 0 && SystemClock.uptimeMillis() >= seekSettleUntil) {
                        circleCover.setProgress((float) pos / dur);
                    }
                    lyricView.updateTime(pos);
                    setTimeText(pos, dur);
                }
                // 每变化 3 秒保存一次进度：任何中断/杀进程后最多丢失 3 秒
                if (current >= 0 && Math.abs(pos - lastSavedPos) >= 3000) {
                    saveNowPlaying(songs.get(current), pos);
                }
            }
            handler.postDelayed(this, 150);
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        final long t0 = System.currentTimeMillis();
        super.onCreate(savedInstanceState);
        dp = getResources().getDisplayMetrics().density;
        android.graphics.Point size = new android.graphics.Point();
        getWindowManager().getDefaultDisplay().getRealSize(size);
        W = size.x; H = size.y;
        if (W < H) { int t = W; W = H; H = t; } // 强制横屏坐标系

        store = new LibraryStore(this);
        loopMode = store.loopMode(); // 恢复上次播放模式，必须在 buildUI 之前
        if (store.firstLaunch()) {   // 全新安装首次启动：默认随机播放
            loopMode = 2;
            store.setLoopMode(2);
        }
        registerMediaObserver();
        buildUI();

        spectrum = new AudioSpectrum();
        player = new MediaPlayer();
        setupMediaSession();
        player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
            @Override public void onCompletion(MediaPlayer mp) {
                if (loopMode == 1) play(current);
                else next();
            }
        });
        handler.post(ticker);

        // 1) 先用上次扫描缓存把首屏填起来（同步但只是读一段 JSON，毫秒级）
        List<Song> cached = filterUnavailable(store.loadSongCache());
        if (!cached.isEmpty()) {
            songs.addAll(cached);
            current = 0; // 仅用于预览选中项，playbackStarted 仍为 false
            updateDrawerData(current);
            updateLibraryData();
            showSongInfo(songs.get(0), ++visualToken);
            syncLikeButtons();
        } else {
            songTitle.setText("正在读取音乐…");
            metaText.setText("首次启动，正在建立媒体索引");
            setTimeText(0, 0);
        }
        final boolean hasCache = !cached.isEmpty();
        Log.d(TAG, "firstFrameReady=" + (System.currentTimeMillis() - t0)
                + " cached=" + cached.size());

        // 2) 有缓存时先起播；后台扫描照常执行（元数据命中缓存时约 0.2s），用于发现 U 盘 / 文件夹变化
        root.post(new Runnable() {
            @Override public void run() {
                if (!hasPermission()) { requestPermission(); return; }
                if (hasCache) {
                    // 恢复上次播放的曲目与进度；play() 会重写 URI，这里保留原进度字段
                    int savedPos = store.lastPlayedPos();
                    int resume = findLastPlayedIndex();
                    if (resume >= 0) {
                        pendingResumeSeek = true;
                        play(resume);
                        saveNowPlaying(songs.get(resume), savedPos); // 恢复被 play() 清零的进度
                    } else {
                        play(0);
                    }
                }
                startStartupScan(true);
            }
        });
    }

    private void registerMediaObserver() {
        if (observerRegistered) return;
        try {
            getContentResolver().registerContentObserver(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, mediaObserver);
            getContentResolver().registerContentObserver(
                    MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI, true, mediaObserver);
            observerRegistered = true;
        } catch (Throwable ignored) { }
    }

    private void unregisterMediaObserver() {
        if (!observerRegistered) return;
        try { getContentResolver().unregisterContentObserver(mediaObserver); } catch (Throwable ignored) { }
        observerRegistered = false;
    }

    /** MediaStore 批量导入时会连发多次通知，合并为一次扫描 */
    private void scheduleChangeScan() {
        handler.removeCallbacks(changeScan);
        changeScanBaseline = scanCount;
        handler.postDelayed(changeScan, CHANGE_DEBOUNCE_MS);
    }

    /** 缓存中的 SAF 歌曲若已没有任何有效目录授权，启动时不展示 */
    private List<Song> filterUnavailable(List<Song> in) {
        List<Song> out = new ArrayList<Song>();
        List<String> trees = store.treeUris();
        boolean anyTree = false;
        for (String t : trees) if (TreeSongScanner.permitted(this, t)) { anyTree = true; break; }
        for (Song s : in) {
            if (s.saf && !anyTree) continue;
            out.add(s);
        }
        // 旧缓存可能含历史重复项：按文件地址去重后再上屏
        return LibraryData.dedup(out);
    }

    // ============ 按屏幕比例动态布局（车机任意分辨率自适应）============
    private int px(float d) { return Math.round(d * dp); }
    private int wp(float ratio) { return Math.round(W * ratio); }
    private int hp(float ratio) { return Math.round(H * ratio); }

    private void buildUI() {
        root = new RelativeLayout(this);
        root.setBackgroundColor(0xFF1A1A1A);
        setContentView(root);

        // 1) 模糊背景层
        blurBg = new ImageView(this);
        blurBg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        root.addView(blurBg, match());

        // 2) 暗化遮罩（上浅下深，突出文字）
        dimLayer = new ImageView(this);
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x22000000, 0x33000000, 0x66000000});
        dimLayer.setBackground(gd);
        root.addView(dimLayer, match());

        // 2b) 切歌渐亮遮罩：纯黑全屏，初始透明。位于模糊背景/暗化层之上、封面及所有控件之下。
        bgBrightScrim = new View(this);
        bgBrightScrim.setBackgroundColor(0xFF000000);
        bgBrightScrim.setAlpha(0f);
        root.addView(bgBrightScrim, match());

        // 3) 左侧封面面板 —— 视频实测：封面圆心(25%W, 38%H)，直径约25%W
        int coverSize = wp(0.355f);
        int coverLeft = wp(0.072f);
        int coverTop = hp(0.075f);
        RelativeLayout coverPanel = new RelativeLayout(this);
        RelativeLayout.LayoutParams cp = new RelativeLayout.LayoutParams(coverSize + px(20), coverSize + px(92));
        cp.leftMargin = coverLeft; cp.topMargin = coverTop;
        root.addView(coverPanel, cp);

        circleCover = new CircleCoverView(this);
        circleCover.setId(0x4000 + 1);
        circleCover.setLayoutParams(new RelativeLayout.LayoutParams(coverSize, coverSize));
        circleCover.setClickable(true);
        circleCover.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { togglePlay(); }
        });
        circleCover.bindSpectrum(spectrum); // 唱臂轴孔脉冲使用同一频谱数据
        coverPanel.addView(circleCover);

        timeText = new TextView(this);
        timeText.setId(0x4000 + 2);
        timeText.setTextSize(14f * dp);
        timeText.setTextColor(0x99FFFFFF); // 副标题同款半透明白，弱化时间视觉权重
        timeText.setTypeface(android.graphics.Typeface.MONOSPACE); // 等宽数字，秒跳不抖
        timeText.setGravity(Gravity.CENTER);
        RelativeLayout.LayoutParams tp = new RelativeLayout.LayoutParams(coverSize + px(60), RelativeLayout.LayoutParams.WRAP_CONTENT);
        tp.addRule(RelativeLayout.BELOW, circleCover.getId());
        tp.topMargin = px(4);
        timeText.setLayoutParams(tp);
        coverPanel.addView(timeText);

        // 4) 右侧信息面板 —— 标题 x≈57%W, y≈18%H
        int infoLeft = wp(0.56f);
        int infoW = wp(0.40f);
        songTitle = new TextView(this);
        songTitle.setTextSize(22f * dp);
        songTitle.setTextColor(Color.WHITE);
        songTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        songTitle.setSingleLine(true);
        songTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        RelativeLayout.LayoutParams stp = new RelativeLayout.LayoutParams(infoW, RelativeLayout.LayoutParams.WRAP_CONTENT);
        stp.leftMargin = infoLeft; stp.topMargin = hp(0.13f);
        root.addView(songTitle, stp);

        metaText = new TextView(this);
        metaText.setTextSize(12f * dp);
        metaText.setTextColor(0x99FFFFFF);
        RelativeLayout.LayoutParams mtp = new RelativeLayout.LayoutParams(infoW, RelativeLayout.LayoutParams.WRAP_CONTENT);
        mtp.leftMargin = infoLeft; mtp.topMargin = hp(0.195f);
        root.addView(metaText, mtp);

        // 5) 歌词区 —— x≈62%W, y≈32%H 起，高度到 78%H
        lyricView = new LyricView(this);
        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(infoW, hp(0.44f));
        lp.leftMargin = infoLeft; lp.topMargin = hp(0.30f);
        root.addView(lyricView, lp);

        // 6) 底部控制栏 —— y≈86%H 居中
        controlBar = new RelativeLayout(this);
        RelativeLayout.LayoutParams cbp = new RelativeLayout.LayoutParams(wp(0.45f), hp(0.16f));
        cbp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        cbp.addRule(RelativeLayout.CENTER_HORIZONTAL);
        cbp.bottomMargin = hp(0.055f);
        root.addView(controlBar, cbp);

        int ctrlH = hp(0.12f);   // 播放/暂停键按原版相对更大，同时加大车机热区
        int sideSize = wp(0.05f);
        // 三键共用一条视觉中心线：图标素材内容都居中，View 中心对齐即视觉对齐
        int iconCenterFromBottom = hp(0.065f);
        btnPlay = icon(R.drawable.ic_home_play_focus, ctrlH, true);
        btnPlay.setId(0x4000 + 3);
        RelativeLayout.LayoutParams bp = new RelativeLayout.LayoutParams(ctrlH, ctrlH);
        bp.addRule(RelativeLayout.CENTER_HORIZONTAL);
        bp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        bp.bottomMargin = Math.max(0, iconCenterFromBottom - ctrlH / 2);
        btnPlay.setLayoutParams(bp);
        controlBar.addView(btnPlay);

        btnPrev = icon(R.drawable.ic_home_last_nomal, sideSize, false);
        btnPrev.setId(0x4000 + 4);
        RelativeLayout.LayoutParams bprev = new RelativeLayout.LayoutParams(sideSize, sideSize);
        bprev.addRule(RelativeLayout.LEFT_OF, btnPlay.getId());
        bprev.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        bprev.rightMargin = wp(0.03f);
        bprev.bottomMargin = Math.max(0, iconCenterFromBottom - sideSize / 2);
        btnPrev.setLayoutParams(bprev);
        controlBar.addView(btnPrev);

        btnNext = icon(R.drawable.ic_next_normal, sideSize, false);
        btnNext.setId(0x4000 + 5);
        RelativeLayout.LayoutParams bnext = new RelativeLayout.LayoutParams(sideSize, sideSize);
        bnext.addRule(RelativeLayout.RIGHT_OF, btnPlay.getId());
        bnext.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        bnext.leftMargin = wp(0.03f);
        bnext.bottomMargin = Math.max(0, iconCenterFromBottom - sideSize / 2);
        btnNext.setLayoutParams(bnext);
        controlBar.addView(btnNext);

        // 喜欢 / 不喜欢 大拇指按钮：沿用三键视觉中心线，车机大热区
        // 用 padding 内缩可见图形（约 85%），使上下边界不超过上一曲/下一曲；View 热区保持 80px 不变
        int thumbSz = wp(0.05f);
        int thumbPad = Math.round(thumbSz * 0.135f);
        // Material 的 up/down 图形在画布内分别偏上/偏下，反向微调使可见区落在 prev/next 边界内
        int thumbNudge = wp(0.0019f);
        btnLike = icon(R.drawable.ic_thumb_up_nomal, thumbSz, false);
        btnLike.setPadding(thumbPad, thumbPad, thumbPad, thumbPad);
        btnLike.setId(0x4000 + 8);
        RelativeLayout.LayoutParams blike = new RelativeLayout.LayoutParams(thumbSz, thumbSz);
        blike.addRule(RelativeLayout.LEFT_OF, btnPrev.getId());
        blike.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        blike.rightMargin = wp(0.018f);
        blike.bottomMargin = Math.max(0, iconCenterFromBottom - thumbSz / 2 - thumbNudge);
        btnLike.setLayoutParams(blike);
        controlBar.addView(btnLike);

        btnDislike = icon(R.drawable.ic_thumb_down_nomal, thumbSz, false);
        btnDislike.setPadding(thumbPad, thumbPad, thumbPad, thumbPad);
        btnDislike.setId(0x4000 + 9);
        RelativeLayout.LayoutParams bdis = new RelativeLayout.LayoutParams(thumbSz, thumbSz);
        bdis.addRule(RelativeLayout.RIGHT_OF, btnNext.getId());
        bdis.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        bdis.leftMargin = wp(0.018f);
        bdis.bottomMargin = Math.max(0, iconCenterFromBottom - thumbSz / 2 + thumbNudge);
        btnDislike.setLayoutParams(bdis);
        controlBar.addView(btnDislike);

        // 下拉菜单入口：1:1 还原初版系统音乐 —— 原版半圆凸起 ic_home_downward（上半圆弧+平底）
        // + 原版 V 形箭头 ic_home_downarrow_nomal。ic_home_downward 为半透明白，叠在深色底上呈现深灰半圆。
        int downW = Math.max(px(120), wp(0.10f));
        int downH = Math.max(px(32), wp(0.025f));
        btnDown = new ImageView(this);
        btnDown.setId(0x4000 + 6);
        btnDown.setImageResource(R.drawable.ic_home_downarrow_nomal);
        btnDown.setScaleType(ImageView.ScaleType.CENTER); // 箭头按原始像素显示，保持初版大小
        btnDown.setBackgroundResource(R.drawable.ic_home_downward); // 原版平底半圆，拉伸贴合按钮
        btnDown.setPadding(px(2), px(2), px(2), px(2)); // 箭头居中；下 padding 从 9 减到 2，V 箭头下移约 3.5dp
        RelativeLayout.LayoutParams bdown = new RelativeLayout.LayoutParams(downW, downH);
        bdown.addRule(RelativeLayout.CENTER_HORIZONTAL);
        bdown.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        bdown.bottomMargin = 0;
        btnDown.setLayoutParams(bdown);
        root.addView(btnDown, bdown);

        btnPrev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                btnPrev.setImageResource(R.drawable.ic_home_last_focus);
                handler.removeCallbacks(restorePrevIcon);
                handler.postDelayed(restorePrevIcon, 250);
                prev();
            }
        });
        btnNext.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                btnNext.setImageResource(R.drawable.ic_next_focus);
                handler.removeCallbacks(restoreNextIcon);
                handler.postDelayed(restoreNextIcon, 250);
                next();
            }
        });
        btnPlay.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { togglePlay(); } });
        btnLike.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleFavorite(); }
        });
        // 长按大拇指：直达媒体库「喜欢」(dim=6) /「不喜欢」(dim=7) 标签。
        // 必须返回 true 吞掉后续 click，否则长按结束仍会触发 onClick 误切收藏状态。
        btnLike.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { openLibraryAtDim(6); return true; }
        });
        btnDislike.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleDislike(); }
        });
        btnDislike.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) { openLibraryAtDim(7); return true; }
        });
        btnDown.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { toggleMenu(); } });

        // 7) 底部弹出菜单 —— 车机版：去掉整体黑色背景/半圆凸起，只保留两个按钮直接浮在模糊封面上
        pullMenu = new RelativeLayout(this);
        pullMenu.setId(0x4000 + 7);
        // 透明容器仍占底部区域，便于点空白处收起菜单
        RelativeLayout.LayoutParams mnp = new RelativeLayout.LayoutParams(matchParent(), hp(0.32f));
        mnp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        pullMenu.setLayoutParams(mnp);
        pullMenu.setVisibility(View.GONE);
        root.addView(pullMenu);

        // 两个圆形按钮容器（居中）
        LinearLayout menuRow = new LinearLayout(this);
        menuRow.setOrientation(LinearLayout.HORIZONTAL);
        menuRow.setGravity(Gravity.CENTER);
        RelativeLayout.LayoutParams mr = new RelativeLayout.LayoutParams(wrap(), wrap());
        mr.addRule(RelativeLayout.CENTER_HORIZONTAL);
        mr.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        // 菜单打开时控制栏已隐藏，三键留在底部原位置即可，放大后不用避让
        mr.bottomMargin = hp(0.02f);
        menuRow.setLayoutParams(mr);
        pullMenu.addView(menuRow);

        // 深灰圆底白图标 + 灰字。车机密度低时固定 dp 会偏小，改为 dp 与屏幕百分比取大值；
        // 触摸区同步放大到与播放控制同量级，图标文字仍居中。
        int iconSz = Math.max(px(56), wp(0.075f));
        int textPx = Math.max(px(11), wp(0.016f));
        int cellW = Math.max(px(96), wp(0.11f));
        int cellH = Math.max(px(104), wp(0.12f));
        menuIconSz = iconSz;
        menuLoop = menuItem(LOOP_NAMES[loopMode], LOOP_ICONS[loopMode], false, iconSz, textPx, cellW, cellH);
        menuList = menuItem("播放列表", R.drawable.ic_pulldown_list_dots, false, iconSz, textPx, cellW, cellH);
        menuLibrary = menuItem("媒体库", R.drawable.ic_pulldown_library_folder, false, iconSz, textPx, cellW, cellH);
        LinearLayout.LayoutParams lpLoop = new LinearLayout.LayoutParams(cellW, cellH);
        lpLoop.rightMargin = px(8);
        menuLoop.setLayoutParams(lpLoop);
        // 媒体库与播放列表交换位置：媒体库居中（两侧留白），播放列表在最右（仅左侧留白）
        LinearLayout.LayoutParams lpMiddle = new LinearLayout.LayoutParams(cellW, cellH);
        lpMiddle.leftMargin = px(8);
        lpMiddle.rightMargin = px(8);
        menuLibrary.setLayoutParams(lpMiddle);
        LinearLayout.LayoutParams lpRight = new LinearLayout.LayoutParams(cellW, cellH);
        lpRight.leftMargin = px(8);
        menuList.setLayoutParams(lpRight);
        menuRow.addView(menuLoop);
        menuRow.addView(menuLibrary);
        menuRow.addView(menuList);

        menuLoop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                loopMode = (loopMode + 1) % 3;
                shuffleHistory.clear(); // 模式切换后旧历史不再可信
                store.setLoopMode(loopMode);
                refreshLoopButton();
            }
        });
        refreshLoopButton(); // 用恢复出的模式刷新图标（menuItem 构造时的资源已正确，这里统一兜底）
        menuList.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleDrawer(); }
        });
        menuLibrary.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                closeMenu();
                openLibrary();
            }
        });

        // 点菜单空白收起
        pullMenu.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeMenu(); }
        });

        // v1.9.159：横滑快进/快退浮层，位于底部控制栏上方；不可点击，避免干扰触摸分发
        seekHud = new SeekHudView(this);
        int hudW = Math.max(px(420), wp(0.42f));
        int hudH = Math.max(px(96), hp(0.15f));
        RelativeLayout.LayoutParams hudLp = new RelativeLayout.LayoutParams(hudW, hudH);
        hudLp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
        hudLp.addRule(RelativeLayout.CENTER_HORIZONTAL);
        hudLp.bottomMargin = hp(0.16f);
        seekHud.setLayoutParams(hudLp);
        seekHud.setVisibility(View.GONE);
        seekHud.setClickable(false);
        seekHud.setFocusable(false);
        root.addView(seekHud);

        // 8/9) 抽屉与媒体库懒加载（第一次打开时才构造），冷启动少建两棵隐藏 View 树

    }

    /** 懒加载播放列表抽屉；未构造时只更新待应用数据，不占用启动时间 */
    private PlaylistDrawer drawer() {
        if (drawer == null) {
            drawer = new PlaylistDrawer(this);
            RelativeLayout.LayoutParams dr = new RelativeLayout.LayoutParams(wp(0.35f), matchParent());
            drawer.setLayoutParams(dr);
            drawer.setVisibility(View.GONE);
            drawer.setOnSongClick(new PlaylistDrawer.OnSongClick() {
                @Override public void onSong(int index) { play(index); }
            });
            root.addView(drawer);
            if (drawerPending != null) drawer.setData(drawerPending, drawerPendingSel);
            if (drawerPendingBase != null) {
                drawer.setPalette(drawerPendingBase.intValue());
                drawerPendingBase = null;
            }
            drawer.setPlaying(drawerPendingPlaying);
            drawerPending = null;
        }
        return drawer;
    }

    /** 懒加载全屏媒体库（Poweramp 风格 P1） */
    private MediaLibraryView library() {
        if (library == null) {
            library = new MediaLibraryView(this, new MediaLibraryView.Callbacks() {
                @Override public void playFromLibrary(List<Song> queue, int index) {
                    MainActivity.this.playFromLibrary(queue, index);
                }
                @Override public void closeLibrary() { MainActivity.this.closeLibrary(); }
                @Override public boolean isCurrent(Song s) { return MainActivity.this.isCurrent(s); }
                @Override public void pickFolder() { MainActivity.this.pickFolder(); }
                @Override public List<String> treeUris() { return store.treeUris(); }
                @Override public void removeTree(String uri) { MainActivity.this.removeTree(uri); }
                @Override public void rescanAll() { MainActivity.this.rescanAll(); }
                @Override public void clearLibrary() { MainActivity.this.clearLibrary(); }
                @Override public void deleteSong(Song s) { MainActivity.this.deleteSongFromLibrary(s); }
            }, store);
            library.setLayoutParams(new RelativeLayout.LayoutParams(matchParent(), matchParent()));
            library.setVisibility(View.GONE);
            root.addView(library);
            if (libraryPending != null) library.setSongs(libraryPending);
            libraryPending = null;
            if (libraryPendingBase != null) {
                library.setPalette(libraryPendingBase.intValue());
                libraryPendingBase = null;
            }
        }
        return library;
    }

    /** 播放列表/媒体库底色随主背景变化；未构造时暂存，懒加载后补应用 */
    private void applyDrawerBase(int base) {
        if (drawer != null) drawer.setPalette(base);
        else drawerPendingBase = Integer.valueOf(base);
        if (library != null) library.setPalette(base);
        else libraryPendingBase = Integer.valueOf(base);
    }

    /** 强调色刷新：抽屉与媒体库已构造则即时重绘，未构造的懒加载时自然取当前 BLUE */
    private void applyAccent() {
        if (drawer != null) drawer.refreshAccent();
        if (library != null) library.refreshAccent();
    }

    private void updateDrawerData(int sel) {
        drawerPending = new ArrayList<Song>(songs);
        drawerPendingSel = sel;
        if (drawer != null) drawer.setData(songs, sel);
    }

    /** 媒体库始终展示全量曲库缓存，避免从分组播放后把浏览上下文缩成子集。 */
    private void updateLibraryData() {
        List<Song> src = filterUnavailable(store.loadSongCache());
        // 清空媒体库后授权目录为空：不再用播放队列回填，也不把当前曲目补回，保证列表保持空。
        final boolean hasTrees = !store.treeUris().isEmpty();
        if (hasTrees && src.isEmpty()) src = LibraryData.dedup(new ArrayList<Song>(songs));
        // 当前曲目若不在全量缓存里（如外部打开），补进去保证高亮/置顶仍可见。
        // 判断用文件地址而非完整 URI：同一文件经不同授权树扫描时 URI 会变，但不能因此重复显示。
        if (hasTrees && current >= 0 && current < songs.size()) {
            Song cur = songs.get(current);
            if (!LibraryData.containsFile(src, cur)) src.add(cur);
        }
        libraryPending = LibraryData.dedup(src);
        if (library != null) library.setSongs(libraryPending);
    }

    private void setDrawerPlaying(boolean on) {
        drawerPendingPlaying = on;
        if (drawer != null) drawer.setPlaying(on);
        // 只在播放中采集频谱；暂停/切歌释放 Visualizer 并保留最后一帧用于定格
        if (spectrum != null) {
            if (on) spectrum.start(player != null ? player.getAudioSessionId() : 0);
            else spectrum.stop();
        }
    }

    /** 播放模式键：图标取自原版三枚语义素材（文字标签已隐藏） */
    private void refreshLoopButton() {
        if (menuLoop == null) return;
        Drawable d = getResources().getDrawable(LOOP_ICONS[loopMode]);
        d.setBounds(0, 0, menuIconSz, menuIconSz);
        menuLoop.setCompoundDrawables(null, d, null, null);
    }

    private int matchParent() { return RelativeLayout.LayoutParams.MATCH_PARENT; }
    private int wrap() { return RelativeLayout.LayoutParams.WRAP_CONTENT; }
    private RelativeLayout.LayoutParams match() { return new RelativeLayout.LayoutParams(matchParent(), matchParent()); }

    private ImageView icon(int res, int size, boolean centerInBar) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setClickable(true);
        iv.setLayoutParams(new RelativeLayout.LayoutParams(size, size));
        return iv;
    }

    /** 菜单项：车机只保留图标，隐藏文字标签；触摸区与单元格尺寸不变，图标居中 */
    private TextView menuItem(String text, int iconRes, boolean active,
                              int iconSize, int textPx, int cellW, int cellH) {
        TextView tv = new TextView(this);
        tv.setText(""); // 隐藏文字标签：车机用不到，保留 TextView 以复用现有点击/刷新逻辑
        tv.setGravity(Gravity.CENTER);
        Drawable d = getResources().getDrawable(iconRes);
        d.setBounds(0, 0, iconSize, iconSize);
        tv.setCompoundDrawables(null, d, null, null);
        tv.setCompoundDrawablePadding(0); // 无文字时不留图标与文字之间的空隙
        tv.setPadding(px(3), px(3), px(3), px(3));
        tv.setMinimumWidth(cellW);
        tv.setMinimumHeight(cellH);
        tv.setClickable(true);
        return tv;
    }

    // ============ 权限 / 扫描 ============
    private boolean hasPermission() {
        if (Build.VERSION.SDK_INT >= 33)
            return checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED;
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }
    private void requestPermission() {
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{Manifest.permission.READ_MEDIA_AUDIO}, REQ_PERM);
        else requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_PERM);
    }
    @Override public void onRequestPermissionsResult(int code, String[] p, int[] g) {
        super.onRequestPermissionsResult(code, p, g);
        if (code == REQ_PERM && g.length > 0 && g[0] == PackageManager.PERMISSION_GRANTED)
            startStartupScan(true);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_TREE && (res != RESULT_OK || data == null || data.getData() == null)) {
            userImporting = false; // 用户取消目录选择：解除豁免，恢复空闲计时
            armIdleBack();
            return;
        }
        if (req != REQ_TREE || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri tree = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(tree,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Exception ignored) { }
        store.addTreeUri(tree.toString());
        forceShuffleMode(); // 每次手动添加媒体目录后切到随机播放
        rescanAll();
    }

    /** 强制切到随机播放并持久化；菜单未构造时只写状态，刷新由 buildUI 兜底 */
    private void forceShuffleMode() {
        loopMode = 2;
        shuffleHistory.clear();
        store.setLoopMode(2);
        refreshLoopButton();
    }

    /** 用户主动重新扫描（含 SAF 目录）；保留当前正在播放的歌，不打断播放 */
    void rescanAll() {
        if (scanInFlight) { pendingRescan = true; return; }
        startScan(false, true); // 用户主动触发：显示导入进度
    }

    /** 打开系统目录选择器（SAF），授权持久化 */
    void pickFolder() {
        userImporting = true; disarmIdleBack(); // 目录选择期间豁免空闲返回
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try { startActivityForResult(i, REQ_TREE); }
        catch (Exception e) { Toast.makeText(this, "无法打开目录选择器", Toast.LENGTH_SHORT).show(); }
    }

    void removeTree(String uri) {
        store.removeTreeUri(uri);
        rescanAll();
    }

    /** 清空媒体库：只清应用内显示与授权目录，不删除任何文件；正在播放的曲目不打断 */
    void clearLibrary() {
        // 释放系统层持久 URI 权限（仅从 App 列表移除不够彻底）
        for (String t : store.treeUris()) {
            try {
                getContentResolver().releasePersistableUriPermission(Uri.parse(t),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Exception ignored) { }
        }
        libraryClearEpoch++;       // 在途扫描结果作废，防止清空后被回填
        pendingRescan = false;
        dismissScanProgress();     // 清空时若正在扫描，关闭进度弹窗
        store.clearLibrary();
        updateLibraryData();       // 无授权目录时不回填当前曲目，列表立即为空
        Toast.makeText(this, "媒体库已清空，文件未删除", Toast.LENGTH_SHORT).show();
    }

    /**
     * 媒体库长按删除：确认后真正删除音频 + 同名歌词 + 封面缓存，并清除库内持久化记录。
     * 文件删除在后台线程；仅当音频删除成功时才动库内记录，失败只提示不改数据。
     */
    void deleteSongFromLibrary(final Song target) {
        if (target == null) return;
        final String addr = LibraryData.fileAddress(target);
        final String key = LibraryStore.key(target);
        // 封面共享判断（主线程先算好）：albumart/a_<albumId> 被同专辑多首共用，仅最后一首删除时才删缓存
        final boolean lastOfAlbum;
        if (target.albumId > 0) {
            int same = 0;
            for (Song s : songs) if (s.albumId == target.albumId) same++;
            lastOfAlbum = same <= 1;
        } else lastOfAlbum = false;

        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = true;
                // 1) 音频文件
                try {
                    if (target.saf && target.uri != null) {
                        ok = DocumentsContract.deleteDocument(getContentResolver(), target.uri);
                    } else if (target.uri != null && "content".equals(target.uri.getScheme())) {
                        getContentResolver().delete(target.uri, null, null);
                    } else if (target.path != null && target.path.length() > 0) {
                        ok = new File(target.path).delete();
                    }
                } catch (Exception e) { ok = false; }
                // 2) 同名歌词（SAF document / 本地文件）
                if (ok && target.lrcUri != null && target.lrcUri.length() > 0) {
                    try {
                        Uri lu = Uri.parse(target.lrcUri);
                        if ("content".equals(lu.getScheme()))
                            DocumentsContract.deleteDocument(getContentResolver(), lu);
                        else new File(target.lrcUri).delete();
                    } catch (Exception ignored) { }
                }
                // 3) 封面缓存：saf_art_<id> 每曲独立直接删；albumart/a_<albumId> 仅最后一首删
                if (ok && target.albumArt != null && target.albumArt.length() > 0) {
                    try {
                        File af = new File(target.albumArt);
                        String nm = af.getName();
                        if (nm.startsWith("saf_art_") || (lastOfAlbum && nm.startsWith("a_"))) af.delete();
                    } catch (Exception ignored) { }
                }
                final boolean finalOk = ok;
                runOnUiThread(new Runnable() {
                    @Override public void run() { finishDeleteSong(target, addr, key, finalOk); }
                });
            }
        }, "DeleteSong").start();
    }

    /** 删除完成回主线程：成功才移除记录并刷新；正在播放的曲目被删则跳下一曲或停止 */
    private void finishDeleteSong(Song target, String addr, String key, boolean ok) {
        if (!ok) {
            Toast.makeText(this, "删除失败：源文件不可写或已被移走，曲库记录未改动", Toast.LENGTH_LONG).show();
            return;
        }
        store.removeSongRecord(key, target.uri == null ? null : target.uri.toString(), addr);
        lrcCache.remove((target.uri == null ? "" : target.uri.toString()) + "|" + target.dateAdded);

        boolean deletedCurrent = current >= 0 && current < songs.size()
                && addr.equals(LibraryData.fileAddress(songs.get(current)));
        int removedBefore = 0;
        for (int i = songs.size() - 1; i >= 0; i--) {
            if (addr.equals(LibraryData.fileAddress(songs.get(i)))) {
                songs.remove(i);
                if (i < current) removedBefore++;
            }
        }
        // 索引平移后旧随机历史已失效，清空避免退回错位曲目
        shuffleHistory.clear();
        if (deletedCurrent) {
            current -= removedBefore;
            if (songs.isEmpty()) {
                current = -1;
                playToken++;
                try { if (player != null) player.reset(); } catch (Exception ignored) { }
                playing = false;
                setDrawerPlaying(false);
                if (songTitle != null) songTitle.setText("PANDAMP");
                if (metaText != null) metaText.setText("");
                if (lyricView != null) lyricView.setNoLyrics();
            } else {
                if (current < 0) current = 0;
                if (current >= songs.size()) current = songs.size() - 1;
                play(current);
            }
        } else {
            current -= removedBefore;
        }
        updateDrawerData(Math.max(0, current));
        if (libraryOpen) updateLibraryData(); // 缓存已更新，重建后已删曲不再出现
        Toast.makeText(this, "已删除歌曲、歌词与封面", Toast.LENGTH_SHORT).show();
    }

    private void startStartupScan(boolean autoPlayFirst) { startScan(autoPlayFirst); }

    /** 后台/定时扫描：不弹进度框，静默完成 */
    private void startScan(final boolean autoPlayFirst) { startScan(autoPlayFirst, false); }

    /**
     * 后台扫描：MediaStore + SAF 全部在子线程完成。
     * 主线程只负责首帧和结果回填，不再被 400+ 个 SAF 文件的元数据读取阻塞。
     * @param showProgress 用户主动扫描时显示导入进度弹窗
     */
    private void startScan(final boolean autoPlayFirst, final boolean showProgress) {
        if (scanInFlight || !hasPermission()) return;
        scanInFlight = true;
        scanCount++;
        final int epoch = libraryClearEpoch;
        lastScanStartMs = System.currentTimeMillis();
        final String keep = (playbackStarted && current >= 0 && current < songs.size()
                && songs.get(current).uri != null) ? songs.get(current).uri.toString() : null;
        final long t0 = System.currentTimeMillis();
        if (showProgress) showScanProgress();
        final TreeSongScanner.ScanCallback cb = showProgress
                ? new TreeSongScanner.ScanCallback() {
                    @Override public void onTotal(int total) {
                        final int t = total;
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (scanProgressBar != null)
                                    scanProgressBar.setMax(Math.max(1, t));
                            }
                        });
                    }
                    @Override public void onProgress(int filesDone, int songsFound, String folder) {
                        long now = System.currentTimeMillis();
                        if (now - lastScanProgressUiMs < 120L) return; // 节流：每 120ms 最多刷新一次
                        lastScanProgressUiMs = now;
                        final int f = filesDone, s = songsFound;
                        final String dir = folder;
                        runOnUiThread(new Runnable() {
                            @Override public void run() { updateScanProgress(f, s, dir); }
                        });
                    }
                }
                : null;
        new Thread(new Runnable() {
            @Override public void run() {
                final List<Song> fresh = collectSongs(cb);
                Log.d(TAG, "backgroundScan=" + (System.currentTimeMillis() - t0)
                        + " count=" + fresh.size());
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        dismissScanProgress(); // 完成即关闭；若显示不足 700ms 会延时关闭（见方法内）
                        scanInFlight = false;
                        userImporting = false; // 导入完成：若仍停在交互界面，按空闲计时自动回播放页
                        armIdleBack();
                        applyScanResult(fresh, autoPlayFirst, keep, epoch);
                        // v1.9.147：仅用户主动扫描（showProgress=true）完成后，返回播放页并开始随机播放；
                        // 后台定时/变化扫描（showProgress=false）不触发，避免打断当前播放。
                        if (showProgress && !songs.isEmpty()) {
                            if (libraryOpen) closeLibrary();
                            if (drawerOpen) closeDrawer();
                            if (menuOpen) closeMenu();
                            forceShuffleMode();
                            play((int) (Math.random() * songs.size()));
                        }
                        if (pendingRescan) {
                            pendingRescan = false;
                            startScan(false);
                        }
                    }
                });
            }
        }, "LibraryScan").start();
    }

    /** 用户主动扫描的进度弹窗：不可取消，扫描结束自动关闭 */
    private void showScanProgress() {
        if (isFinishing()) return;
        userImporting = true; disarmIdleBack(); // 用户主动导入期间暂停空闲返回
        dismissScanProgressNow(); // 立即清掉可能还在延时关闭的旧弹窗
        int pad = (int) (16 * dp);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad, pad, pad);
        box.setMinimumWidth((int) (340 * dp)); // 避免默认 wrap_content 过窄导致标题换行

        TextView title = new TextView(this);
        title.setText("正在导入媒体目录");
        title.setTextSize(17f);
        title.setTextColor(0xFFFFF4DC); // 与 App 暖白色系一致
        box.addView(title);

        scanProgressCount = new TextView(this);
        scanProgressCount.setText("正在读取媒体库…");
        scanProgressCount.setTextSize(14f);
        scanProgressCount.setTextColor(0xFFE8E8E8);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp1.topMargin = (int) (12 * dp);
        scanProgressCount.setLayoutParams(lp1);
        box.addView(scanProgressCount);

        scanProgressFolder = new TextView(this);
        scanProgressFolder.setTextSize(12f);
        scanProgressFolder.setTextColor(0xFF9A9A9A);
        scanProgressFolder.setSingleLine(true);
        scanProgressFolder.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        box.addView(scanProgressFolder);

        // 确定型进度条：总数由后台预统计后回填，进度随已检查文件数增长。
        // 不再用不确定条——系统着色下它会显示成一条静止的实心白条，看不出任何变化。
        scanProgressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        scanProgressBar.setIndeterminate(false);
        scanProgressBar.setMax(100);
        scanProgressBar.setProgress(0);
        android.content.res.ColorStateList tint = android.content.res.ColorStateList.valueOf(0xFFFFF4DC);
        if (Build.VERSION.SDK_INT >= 21) {
            scanProgressBar.setProgressTintList(tint);
            scanProgressBar.setProgressBackgroundTintList(
                    android.content.res.ColorStateList.valueOf(0xFF3A3A3A));
        }
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp2.topMargin = (int) (12 * dp);
        scanProgressBar.setLayoutParams(lp2);
        box.addView(scanProgressBar);

        try {
            scanProgressDialog = new AlertDialog.Builder(this)
                    .setView(box)
                    .setCancelable(false) // 扫描中不允许取消，避免结果回填时状态错乱
                    .create();
            scanProgressDialog.show();
            scanProgressShowMs = System.currentTimeMillis();
            lastScanProgressUiMs = scanProgressShowMs;
        } catch (Throwable t) {
            scanProgressDialog = null; // 弹窗失败不影响扫描本身
        }
    }

    /** 主线程刷新进度文案 */
    private void updateScanProgress(int files, int songs, String folder) {
        if (scanProgressDialog == null || !scanProgressDialog.isShowing()) return;
        if (scanProgressCount != null)
            scanProgressCount.setText("已检查 " + files + " 个文件 · 发现 " + songs + " 首歌曲");
        if (scanProgressFolder != null && folder != null && folder.length() > 0) {
            String f = folder.startsWith("/") ? folder.substring(1) : folder;
            scanProgressFolder.setText("当前目录：" + f);
        }
        if (scanProgressBar != null) {
            if (Build.VERSION.SDK_INT >= 24) scanProgressBar.setProgress(files, true);
            else scanProgressBar.setProgress(files);
        }
    }

    private void dismissScanProgress() {
        if (scanProgressDialog == null) return;
        // 缓存全命中时扫描仅 0.2s，弹窗一闪而过反而让人困惑；保证至少显示 700ms
        long shown = System.currentTimeMillis() - scanProgressShowMs;
        if (shown < SCAN_PROGRESS_MIN_MS && !isFinishing()) {
            final AlertDialog dlg = scanProgressDialog;
            handler.postDelayed(new Runnable() {
                @Override public void run() {
                    if (scanProgressDialog == dlg) dismissScanProgressNow();
                }
            }, SCAN_PROGRESS_MIN_MS - shown);
            return;
        }
        dismissScanProgressNow();
    }

    private void dismissScanProgressNow() {
        if (scanProgressDialog != null) {
            try { if (scanProgressDialog.isShowing()) scanProgressDialog.dismiss(); }
            catch (Throwable ignored) { }
            scanProgressDialog = null;
        }
        scanProgressCount = null;
        scanProgressFolder = null;
        scanProgressBar = null;
    }

    /** 只做 IO / 查询，不碰任何 View，可在后台线程调用 */
    private List<Song> collectSongs(TreeSongScanner.ScanCallback cb) {
        List<Song> out = new ArrayList<Song>();
        List<String> trees = store.treeUris();

        // 曲库只来自 SAF 授权目录：未授权任何目录时返回空，不再 MediaStore 全量导入
        if (trees.isEmpty()) {
            if (cb != null) cb.onTotal(0);
            return out;
        }
        if (cb != null) {
            int total = 0;
            for (String tree : trees) total += TreeSongScanner.countAudio(this, tree);
            cb.onTotal(total);
        }
        // 按文件地址去重：父目录/子目录都被授权时，同一文件会被扫到两次，
        // 但两次的 SAF 完整 URI 因 tree 段不同而不同；documentId 才是稳定地址。
        java.util.Set<String> seen = new java.util.HashSet<String>();
        for (String tree : trees) {
            for (Song s : TreeSongScanner.scan(this, tree, store, cb)) {
                String key = LibraryData.fileAddress(s);
                if (seen.add(key)) out.add(s);
            }
        }
        // 封面兜底：SAF 内嵌封面缺失时，按 文件名+时长 匹配 MediaStore 取 albumId
        fillAlbumArtFromMediaStore(out);
        return out;
    }

    /** 封面兜底匹配键：去扩展名文件名(小写) + 时长(秒)，仅用于和 MediaStore 匹配 albumId，不用于曲库去重 */
    private static String mediaMatchKey(Song s) {
        String name = s.fileName;
        if (name == null || name.length() == 0) name = baseName(s.path);
        if (name == null || name.length() == 0) name = nz(s.title);
        return name.toLowerCase(java.util.Locale.US) + "|" + (s.duration / 1000L);
    }

    /**
     * 封面兜底：SAF 曲目多无内嵌封面，按 文件名+时长 在 MediaStore 中匹配 albumId，
     * 再走 albumart content URI 读流缓存成本地文件。MediaStore 只作封面数据源，不进曲库。
     */
    private void fillAlbumArtFromMediaStore(List<Song> songs) {
        boolean need = false;
        for (Song s : songs) if (s.albumArt == null) { need = true; break; }
        if (!need) return;

        java.util.Map<String, Long> albumByKey = new java.util.HashMap<String, Long>();
        Cursor c = null;
        try {
            String[] proj = { MediaStore.Audio.Media.ALBUM_ID,
                    MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.DATA };
            c = getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, proj,
                    MediaStore.Audio.Media.IS_MUSIC + "=1", null, null);
            if (c != null && c.moveToFirst()) {
                do {
                    long aid;
                    try { aid = c.getLong(0); } catch (Throwable t) { continue; }
                    if (aid <= 0) continue;
                    long dur = c.getLong(1);
                    String fn = baseName(nz(c.getString(2)));
                    if (fn.length() == 0) continue;
                    String key = fn.toLowerCase(java.util.Locale.US) + "|" + (dur / 1000L);
                    if (!albumByKey.containsKey(key)) albumByKey.put(key, aid);
                } while (c.moveToNext());
            }
        } catch (Throwable ignored) {
        } finally { if (c != null) c.close(); }
        if (albumByKey.isEmpty()) return;

        java.util.Map<Long, String> artCache = new java.util.HashMap<Long, String>();
        for (Song s : songs) {
            if (s.albumArt != null) continue;
            Long aid = albumByKey.get(mediaMatchKey(s));
            if (aid == null || aid <= 0) continue;
            if (!artCache.containsKey(aid)) artCache.put(aid, nz(getAlbumArtPath(aid)));
            String art = artCache.get(aid);
            if (art.length() > 0) s.albumArt = art;
        }
    }

    /** 对比扫描结果是否真的发生变化，避免每次轮询都提示用户 */
    private static String songSignature(Song s) {
        String uri = s.uri == null ? "" : s.uri.toString();
        String title = s.title == null ? "" : s.title;
        return uri + "|" + s.dateAdded + "|" + s.duration + "|" + title;
    }

    private static boolean libraryChanged(List<Song> oldList, List<Song> newList) {
        if (oldList.size() != newList.size()) return true;
        java.util.HashSet<String> set = new java.util.HashSet<String>();
        for (Song s : oldList) set.add(songSignature(s));
        for (Song s : newList) if (!set.remove(songSignature(s))) return true;
        return !set.isEmpty();
    }

    /** 扫描结果回填主线程；正在播放的歌即使已不在媒体库也保留在队列里，避免打断播放 */
    private void applyScanResult(List<Song> fresh, boolean autoPlayFirst, String keepUri, int epoch) {
        if (epoch != libraryClearEpoch) return; // 清空媒体库后的在途扫描结果直接丢弃
        fresh = LibraryData.dedup(fresh);
        final boolean changed = !autoPlayFirst && libraryChanged(songs, fresh);
        final boolean hasTrees = !store.treeUris().isEmpty();
        if (hasTrees && keepUri != null && current >= 0 && current < songs.size()) {
            boolean found = false;
            for (Song s : fresh) if (s.uri != null && keepUri.equals(s.uri.toString())) { found = true; break; }
            // URI 变了但文件还在时不重复补入，否则正在播放的歌会在媒体库里出现两份
            if (!found && !LibraryData.containsFile(fresh, songs.get(current))) fresh.add(0, songs.get(current));
        }
        songs.clear();
        songs.addAll(fresh);
        store.saveSongCache(songs);

        int sel = -1;
        if (keepUri != null) {
            for (int i = 0; i < songs.size(); i++) {
                if (songs.get(i).uri != null && keepUri.equals(songs.get(i).uri.toString())) { sel = i; break; }
            }
        }
        if (sel >= 0) current = sel;
        updateDrawerData(sel >= 0 ? sel : current);
        updateLibraryData();
        syncLikeButtons();
        if (changed) {
            shuffleHistory.clear(); // 列表重建后旧索引可能已错位
            Toast.makeText(this, "媒体库已更新", Toast.LENGTH_SHORT).show();
        }

        if (autoPlayFirst && !playbackStarted && !songs.isEmpty()) {
            play(0);
        } else if (songs.isEmpty()) {
            songTitle.setText("没有找到音乐");
            metaText.setText("请在媒体库中点「目录」添加音乐文件夹");
            setTimeText(0, 0);
            Toast.makeText(this, "没有找到音乐，请在媒体库中点「目录」添加", Toast.LENGTH_LONG).show();
        }
    }

    private static String parentOf(String path) {
        if (path == null || path.length() == 0) return "";
        File f = new File(path);
        String p = f.getParent();
        return p == null ? "" : p;
    }

    /**
     * 取专辑封面路径（在后台扫描线程调用）。
     * Android 10+ 的 MediaStore.Audio.Albums.ALBUM_ART 已不可用（实测 Android 15 全为 NULL），
     * 必须从 albumart content:// URI 读流并缓存成本地文件；BitmapFactory.decodeFile 仍可继续用。
     */
    private String getAlbumArtPath(long albumId) {
        if (albumId <= 0) return null;
        // 统一用 albumart content URI 读流：Android 6~15 均可用，避免旧 ALBUM_ART 私有路径读不到
        File dir = new File(getCacheDir(), "albumart");
        File f = new File(dir, "a_" + albumId + ".jpg");
        if (f.exists() && f.length() > 0) return f.getAbsolutePath();
        InputStream in = null;
        FileOutputStream os = null;
        File tmp = new File(dir, "a_" + albumId + ".tmp");
        try {
            Uri artUri = ContentUris.withAppendedId(
                    Uri.parse("content://media/external/audio/albumart"), albumId);
            in = getContentResolver().openInputStream(artUri);
            if (in == null) return null;
            if (!dir.exists() && !dir.mkdirs()) return null;
            os = new FileOutputStream(tmp);
            byte[] buf = new byte[8192];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) { os.write(buf, 0, n); total += n; }
            os.flush();
            os.close(); os = null;
            in.close(); in = null;
            if (total > 0 && tmp.renameTo(f)) return f.getAbsolutePath();
        } catch (Throwable ignored) {
        } finally {
            if (os != null) try { os.close(); } catch (Throwable ignored) { }
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
            tmp.delete();
        }
        // 兜底：旧字段路径（部分老系统 content URI 无封面时尝试）
        Cursor c = null;
        try {
            Uri uri = MediaStore.Audio.Albums.EXTERNAL_CONTENT_URI;
            c = getContentResolver().query(ContentUris.withAppendedId(uri, albumId),
                    new String[]{MediaStore.Audio.Albums.ALBUM_ART}, null, null, null);
            if (c != null && c.moveToFirst()) {
                String s = c.getString(0);
                if (s != null && new File(s).exists()) return s;
            }
        } catch (Exception ignored) {} finally { if (c != null) c.close(); }
        return null;
    }

    // ============ 播放状态持久化 ============
    /** 记录当前曲目与进度到 SharedPreferences（轻量，调用频率受控） */
    private void saveNowPlaying(Song s, int pos) {
        if (s == null) return;
        store.saveLastPlayed(s.uri == null ? "" : s.uri.toString(), s.path, pos);
        lastSavedPos = pos;
    }

    /** 按 URI→path→文件名 的顺序在媒体库中定位上次曲目，返回 -1 表示已不存在 */
    private int findLastPlayedIndex() {
        String u = store.lastPlayedUri();
        String path = store.lastPlayedPath();
        if (u.length() == 0 && path.length() == 0) return -1;
        // 第一轮：完整 URI 精确匹配
        if (u.length() > 0) {
            for (int i = 0; i < songs.size(); i++) {
                Song s = songs.get(i);
                if (s.uri != null && u.equals(s.uri.toString())) return i;
            }
        }
        // 第二轮：path / fileName 匹配（MediaStore id 或 uri 变但文件仍在）
        for (int i = 0; i < songs.size(); i++) {
            Song s = songs.get(i);
            if (path.length() > 0 && (path.equals(s.path) || path.equals(s.fileName))) return i;
        }
        return -1;
    }

    // ============ 车机 / 方向盘媒体键 ============
    private void setupMediaSession() {
        mediaSession = new MediaSession(this, "PANDAMP");
        mediaSession.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        mediaSession.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { armIdleBack(); if (!playing) togglePlay(); }
            @Override public void onPause() { armIdleBack(); if (playing) togglePlay(); }
            @Override public void onSkipToNext() { armIdleBack(); flashNext(); next(); }
            @Override public void onSkipToPrevious() { armIdleBack(); flashPrev(); prev(); }
            @Override public boolean onMediaButtonEvent(Intent e) {
                KeyEvent k = e.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                if (k != null && k.getAction() == KeyEvent.ACTION_DOWN
                        && handleMediaKey(k.getKeyCode())) return true;
                return super.onMediaButtonEvent(e);
            }
        });
        mediaSession.setActive(true);
        syncMediaSession();
    }

    /** 同步播放状态/曲目信息，车机媒体页与按键都依赖它 */
    private void syncMediaSession() {
        if (mediaSession == null) return;
        long pos = 0;
        try { if (player != null) pos = player.getCurrentPosition(); } catch (Exception ignored) { }
        int state = playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        mediaSession.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                .setState(state, pos, 1f).build());
        if (current >= 0 && current < songs.size()) {
            Song s = songs.get(current);
            MediaMetadata.Builder mb = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, s.title == null ? "" : s.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, s.artist == null ? "" : s.artist)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, s.album == null ? "" : s.album)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, s.duration);
            mediaSession.setMetadata(mb.build());
        }
    }

    /** 方向盘/线控常用键码；返回 true 表示已消费 */
    private boolean handleMediaKey(int code) {
        armIdleBack(); // 方向盘/线控按键也算用户操作，重置空闲计时
        switch (code) {
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                flashNext(); next(); return true;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                flashPrev(); prev(); return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
            case KeyEvent.KEYCODE_HEADSETHOOK:
                togglePlay(); return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                if (!playing) togglePlay(); return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (playing) togglePlay(); return true;
            default: return false;
        }
    }

    /** MediaSession 未接住时（如部分车机直接发 KeyEvent）由 Activity 兜底 */
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN
                && event.getRepeatCount() == 0
                && handleMediaKey(event.getKeyCode())) return true;
        return super.dispatchKeyEvent(event);
    }

    // ============ 播放控制 ============
    private void play(int idx) { play(idx, true); }

    /** recordHistory=false 用于从随机历史回退，避免刚弹栈的曲子又被压回去 */
    private void play(int idx, boolean recordHistory) {
        if (idx < 0 || idx >= songs.size()) return;
        cancelSeekGesture(true); // 切歌/自动跳曲时终止在途手势预览
        seekSettleUntil = 0L;
        if (recordHistory && current >= 0 && current != idx) {
            shuffleHistory.add(current);
            if (shuffleHistory.size() > 200) shuffleHistory.remove(0);
        }
        // 切歌才渐亮：新背景就绪后从暗渐亮（含自动跳曲/方向盘/媒体键）。
        // 冷启动不走 play；单曲循环重播同一首(current==idx)不算切歌，均不触发。
        if (current != idx) bgBrightPending = true;
        current = idx;
        playbackStarted = true;
        final Song s = songs.get(idx);
        // 记住当前曲目：下次启动恢复到同一首（进度在 ticker/onPause 中持续保存）
        saveNowPlaying(s, 0);
        final int token = ++playToken;

        // ---- UI 反馈：全部留在主线程，都是轻量操作，立即响应点击 ----
        playing = false;
        circleCover.setSpinning(false);
        circleCover.setProgress(0f); // 切歌时瞬时归零，之后按帧匀速静扫
        circleCover.setDuration(s.duration > 0 ? s.duration : 1L);
        circleCover.cueTonearm(); // 唱臂即时回臂（反馈不等待封面解码）；淡入移到封面/背景就绪后触发
        btnPlay.setImageResource(R.drawable.ic_home_play_focus); // 奶油白双竖条(暂停键)
        setDrawerPlaying(false);
        showSongInfo(s, ++visualToken);   // 内部已异步（歌词/封面/模糊全在后台）
        updateDrawerData(current);
        // 媒体库可见时只重排歌曲列表并回顶，不重建队列/不重置用户的分组下钻位置。
        if (libraryOpen) library().onCurrentChanged();
        syncLikeButtons();
        syncMediaSession();

        // ---- 播放器 I/O：reset + setDataSource 是同步慢操作，移到单线程串行执行 ----
        playerOps.execute(new Runnable() {
            @Override public void run() {
                if (token != playToken) return; // 已被更新的切歌取代，丢弃这次慢操作
                try {
                    player.reset();
                    player.setDataSource(MainActivity.this, s.uri);
                    // 媒体库可能含失效路径（MediaStore 脏数据），失败时跳到下一首而不是卡死
                    player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                        @Override public boolean onError(MediaPlayer mp, int what, int extra) {
                            if (token != playToken) return true;
                            runOnUiThread(new Runnable() {
                                @Override public void run() { handlePlayFailure(token); }
                            });
                            return true;
                        }
                    });
                    player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                        @Override public void onPrepared(MediaPlayer mp) {
                            if (token != playToken || current < 0 || current >= songs.size()) return;
                            playErrorStreak = 0;
                            Song ps = songs.get(current);
                            long dur = mp.getDuration();
                            circleCover.setDuration(dur > 0 ? dur : ps.duration);
                            circleCover.setProgress(0f);
                            circleCover.setSpinning(true);
                            playing = true;
                            btnPlay.setImageResource(R.drawable.ic_home_play_focus);
                            setDrawerPlaying(true);
                            syncMediaSession();
                            store.bumpPlay(LibraryStore.key(ps));
                            store.addRecent(LibraryStore.key(ps));
                            // 恢复上次播放位置：只在启动恢复的首次 prepared 生效，避免切歌误跳转
                            if (pendingResumeSeek) {
                                pendingResumeSeek = false;
                                try {
                                    int rp = store.lastPlayedPos();
                                    int max = dur > 0 ? (int) dur : 0;
                                    if (rp > 0 && (max == 0 || rp < max - 1000)) mp.seekTo(rp);
                                } catch (Exception ignored) { }
                            }
                            mp.start();
                        }
                    });
                    player.prepareAsync();
                } catch (Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() { handlePlayFailure(token); }
                    });
                }
            }
        });
    }

    /** 播放失败：恢复 UI 并自动尝试下一首，最多尝试一轮避免脏数据死循环 */
    private void handlePlayFailure(final int token) {
        if (token != playToken) return;
        playing = false;
        btnPlay.setImageResource(R.drawable.ic_home_pause_focus);
        circleCover.setSpinning(false);
        setDrawerPlaying(false);
        // 失败的曲目不应留在随机历史里，否则「上一曲」会退回一首根本播不了的歌
        if (!shuffleHistory.isEmpty() && shuffleHistory.get(shuffleHistory.size() - 1) == current)
            shuffleHistory.remove(shuffleHistory.size() - 1);
        playErrorStreak++;
        if (playErrorStreak <= songs.size()) {
            handler.post(new Runnable() {
                @Override public void run() { if (token == playToken) next(); }
            });
        } else {
            playErrorStreak = 0;
            Toast.makeText(this, "没有可播放的音频文件", Toast.LENGTH_SHORT).show();
        }
    }

    /** 标题/副标题过长时按可用宽度缩小字号，尽量完整显示（不再直接省略号截断） */
    private void fitTextWidth(final TextView tv, final float maxSize, final float minSize) {
        final Runnable fit = new Runnable() {
            @Override public void run() {
                int avail = tv.getWidth() - tv.getPaddingLeft() - tv.getPaddingRight();
                CharSequence txt = tv.getText();
                if (tv.getWidth() <= 0) { tv.post(this); return; } // 首次布局未完成时等宽度就绪
                if (avail <= 0 || txt == null || txt.length() == 0) return;
                float usable = avail * 0.96f; // 留 4% 余量，避免字体度量误差导致末尾仍被切
                tv.setTextSize(maxSize); // 先恢复基准字号（原 setTextSize 单位，保持与设值一致）
                float w = tv.getPaint().measureText(txt.toString());
                if (w > usable) {
                    float size = maxSize * usable / w;
                    if (size < minSize) size = minSize; // 极低下限，仅防极端长串缩到不可读
                    tv.setTextSize(size);
                }
            }
        };
        fit.run();
    }

    /** 立即更新文字/歌词，封面与模糊背景放到后台解码，避免首帧卡顿 */
    private void showSongInfo(Song s, final int token) {
        String title = s.title == null ? "未知歌曲" : s.title;
        String artist = (s.artist == null || s.artist.isEmpty() || "<unknown>".equals(s.artist)) ? "未知艺术家" : s.artist;
        String album = (s.album == null || s.album.isEmpty() || "<unknown>".equals(s.album)) ? "未知专辑" : s.album;
        songTitle.setText(artist + " - " + title);
        metaText.setText("演唱：" + artist + "    专辑：" + album);
        fitTextWidth(songTitle, 22f * dp, 6f * dp);
        fitTextWidth(metaText, 12f * dp, 6f * dp);
        setTimeText(0, s.duration);
        // 用 URI 做缓存键（id 在 SAF / 旧缓存里可能重复或为 0）
        String lrcKey = (s.uri == null ? "" : s.uri.toString()) + "|" + s.dateAdded;
        // 关键优化：歌词查找（findLrc 最多上百次 I/O）+ 文件读取全部移到后台线程，
        // 切歌时 UI 线程不再同步扫文件系统，消除「顿一下」。
        // 进入留白态：不画旧歌词也不画时钟，等后台结果出来再一次性落定，避免歌词/时钟交替闪现。
        lyricView.clearLyricsOnly();
        applyVisualAsync(s, token, lrcKey);
    }

    private void applyVisualAsync(final Song s, final int token, final String lrcKey) {
        new Thread(new Runnable() {
            @Override public void run() {
                // 1) 歌词查找 + 读取放到后台：findLrc 未命中缓存时最坏上百次 I/O，
                //    是随机切歌「顿一下」的主因；此处不再阻塞 UI 线程。
                //    只缓存找到的文本；不缓存「未找到」，保留补放 lrc 后下次切歌生效的语义。
                String external = lrcCache.get(lrcKey);
                if (external == null) {
                    String src = findLrc(s);
                    if (src != null) {
                        String text = LyricView.readLrcSource(getApplicationContext(), src);
                        if (text != null) lrcCache.put(lrcKey, text);
                        external = text;
                    }
                }
                final String finalExternal = external;

                // 2) 封面解码 + 模糊（原后台逻辑）
                Bitmap art = null;
                try { if (s.albumArt != null) art = BitmapFactory.decodeFile(s.albumArt); } catch (Throwable ignored) { }
                // 系统清理缓存目录后，歌曲缓存里记录的本地封面路径会失效：按 albumId 重新取流
                if (art == null && !s.saf && s.albumId > 0 && s.albumArt != null) {
                    String refreshed = getAlbumArtPath(s.albumId);
                    if (refreshed != null) {
                        s.albumArt = refreshed;
                        try { art = BitmapFactory.decodeFile(refreshed); } catch (Throwable ignored) { }
                    }
                }
                if (art == null) {
                    try { art = BitmapFactory.decodeResource(getResources(), R.drawable.demo_album); }
                    catch (Throwable ignored) { }
                }
                final Bitmap finalArt = art;
                final Bitmap blur = art == null ? null : makeBlurBitmap(art);
                // 外置歌词没找到时，才读 MP3 内嵌歌词（USLT）
                final String embedded = finalExternal == null ? readEmbeddedLyrics(s) : null;

                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (token != visualToken) return; // 切歌竞态：旧结果直接丢弃
                        if (finalArt != null) circleCover.setCoverBitmap(finalArt);
                        blurBg.setImageBitmap(blur);
                        if (bgBrightPending) {           // 切歌才渐亮；冷启动首次填屏保持原亮度
                            bgBrightPending = false;
                            armBgBrighten();
                        }
                        circleCover.playEntryAnimation(); // 新封面/新背景就绪后再淡入，避免旧画面淡入后被硬切替换
                        int base = coverBaseColor(finalArt);
                        int accent = accentFromBase(base);
                        BLUE = uiAccent(base);            // 全界面强调色随当前封面主色同步变化
                        applyDrawerBase(base);            // 播放列表底色随当前主背景同步变化
                        applyAccent();                    // 抽屉/媒体库强调色与已缓存控件同步刷新
                        circleCover.setCableColor(accent); // 线缆随当前封面/背景主色变化
                        if (finalExternal != null && lyricView.loadLrcText(finalExternal)) {
                            Log.d("Lrc", "loaded external song=" + s.title);
                        } else if (embedded != null && lyricView.loadLrcText(embedded)) {
                            Log.d("Lrc", "loaded embedded song=" + s.title);
                        } else {
                            // 确实无歌词：退出留白态，落定时钟（loadLrcText 成功时已自行清 loading）
                            lyricView.setNoLyrics();
                        }
                    }
                });
            }
        }, "CoverDecode").start();
    }

    /** 从封面取原始主色（未向白混），供全界面强调色与线缆颜色派生 */
    private static int coverBaseColor(Bitmap art) {
        if (art == null) return 0xFFD9A86C;
        try {
            Bitmap small = Bitmap.createScaledBitmap(art, 8, 8, true);
            long r = 0, g = 0, b = 0;
            int n = 0;
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 8; x++) {
                    int c = small.getPixel(x, y);
                    r += Color.red(c); g += Color.green(c); b += Color.blue(c); n++;
                }
            }
            return Color.rgb((int) (r / n), (int) (g / n), (int) (b / n));
        } catch (Throwable ignored) {
            return 0xFFD9A86C;
        }
    }

    /** 界面强调色：取封面主色色相、强制提高饱和度与明度，作为选中/波形/进度等点缀色 */
    private static int uiAccent(int base) {
        float[] hsv = new float[3];
        Color.colorToHSV(base, hsv);
        if (hsv[1] < 0.12f) return 0xFFC8D2DC; // 近灰封面：中性冷浅色，避免伪色相突兀
        hsv[1] = Math.max(hsv[1], 0.55f);      // 保证鲜艳
        hsv[2] = Math.max(hsv[2], 0.85f);      // 保证在深底上清晰
        return Color.HSVToColor(hsv);
    }

    /** 取某色的 RGB 换 alpha，用于强调色的 20%/60% 半透明版本 */
    static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    /** 主色向白混 55%，继续给线缆/控件使用，保持与白色控件体系协调 */
    private static int accentFromBase(int base) {
        int r = Color.red(base), g = Color.green(base), b = Color.blue(base);
        r += (255 - r) * 55 / 100;
        g += (255 - g) * 55 / 100;
        b += (255 - b) * 55 / 100;
        return Color.rgb(r, g, b);
    }

    /** 读取 MP3 内嵌歌词（ID3 USLT），仅作外置 lrc 缺失时的兜底 */
    private String readEmbeddedLyrics(Song s) {
        if (s == null || s.uri == null || Build.VERSION.SDK_INT < 29) return null;
        android.media.MediaMetadataRetriever mmr = new android.media.MediaMetadataRetriever();
        try {
            mmr.setDataSource(this, s.uri);
            return mmr.extractMetadata(29); // METADATA_KEY_LYRICS
        } catch (Throwable ignored) {
            return null;
        } finally {
            try { mmr.release(); } catch (Throwable ignored) { }
        }
    }

    /** 根据当前歌曲的收藏/不喜欢状态刷新两个大拇指图标（互斥） */
    private void syncLikeButtons() {
        boolean fav = false, dis = false;
        if (current >= 0 && current < songs.size()) {
            String k = LibraryStore.key(songs.get(current));
            fav = store.isFavorite(k);
            dis = store.isDisliked(k);
        }
        btnLike.setImageResource(fav ? R.drawable.ic_thumb_up_focus : R.drawable.ic_thumb_up_nomal);
        btnDislike.setImageResource(dis ? R.drawable.ic_thumb_down_focus : R.drawable.ic_thumb_down_nomal);
    }

    private void toggleFavorite() {
        if (current < 0 || current >= songs.size()) return;
        String k = LibraryStore.key(songs.get(current));
        boolean on = !store.isFavorite(k);
        store.setFavorite(k, on);
        if (on) store.setDisliked(k, false); // 互斥
        syncLikeButtons();
        if (libraryOpen) updateLibraryData();
        // 不弹 Toast：提示会遮挡控制栏与下箭头
    }

    private void toggleDislike() {
        if (current < 0 || current >= songs.size()) return;
        String k = LibraryStore.key(songs.get(current));
        boolean on = !store.isDisliked(k);
        store.setDisliked(k, on);
        if (on) store.setFavorite(k, false); // 互斥
        syncLikeButtons();
        if (libraryOpen) updateLibraryData();
        // 不弹 Toast：与收藏键一致，避免遮挡控制栏
    }

    private static String nz(String v) { return v == null ? "" : v; }

    private static String baseName(String path) {
        if (path == null || path.length() == 0) return "";
        String n = new File(path).getName();
        int dot = n.lastIndexOf('.');
        if (dot > 0) n = n.substring(0, dot);
        return n.trim();
    }

    /** 查找歌词：SAF 预匹配 > 音频同目录同名 > 标题/歌手组合 > 常见歌词目录 */
    private String findLrc(Song s) {
        if (s == null) return null;
        if (s.lrcUri != null && s.lrcUri.length() > 0) return s.lrcUri;

        java.util.List<String> bases = new ArrayList<String>();
        addLrcBase(bases, s.fileName);
        addLrcBase(bases, s.title);
        String artist = s.artist;
        if (artist != null && artist.length() > 0 && !"<unknown>".equals(artist)) {
            addLrcBase(bases, artist + " - " + s.title);
            addLrcBase(bases, s.title + " - " + artist);
            addLrcBase(bases, artist + "-" + s.title);
        }
        if (bases.isEmpty()) return null;

        java.util.List<String> dirs = new ArrayList<String>();
        String parent = parentOf(s.path);
        if (parent.length() > 0) dirs.add(parent);
        String[] common = {"/sdcard/Lyrics", "/sdcard/Music/Lyrics", "/sdcard/Music",
                "/sdcard/音乐", "/sdcard/", "/storage/emulated/0/Lyrics",
                "/storage/emulated/0/Music/Lyrics", "/storage/emulated/0/Music"};
        for (String d : common) if (!dirs.contains(d)) dirs.add(d);

        for (String dir : dirs) {
            for (String base : bases) {
                File f = new File(dir, base + ".lrc");
                if (f.isFile()) return f.getAbsolutePath();
                File upper = new File(dir, base + ".LRC");
                if (upper.isFile()) return upper.getAbsolutePath();
            }
        }
        return null;
    }

    private static void addLrcBase(java.util.List<String> out, String v) {
        if (v == null) return;
        String b = v.trim();
        if (b.length() > 0 && !out.contains(b)) out.add(b);
    }

    private void togglePlay() {
        if (songs.isEmpty()) return;
        if (playing) {
            try { player.pause(); } catch (IllegalStateException ignored) { }
            playing = false;
            btnPlay.setImageResource(R.drawable.ic_home_pause_focus); // 奶油白三角(播放键)
            circleCover.setSpinning(false);
            setDrawerPlaying(false);
        } else {
            // start 可能与后台 setDataSource 并发，保护起来避免 IllegalStateException 崩溃
            try { player.start(); } catch (IllegalStateException ignored) { }
            playing = true;
            btnPlay.setImageResource(R.drawable.ic_home_play_focus);
            circleCover.setSpinning(true);
            setDrawerPlaying(true);
        }
        syncMediaSession();
    }

    private void next() {
        if (songs.isEmpty()) return;
        int idx;
        if (loopMode == 2) idx = (int)(Math.random() * songs.size());
        else idx = (current + 1) % songs.size();
        play(idx);
    }
    private void prev() {
        if (songs.isEmpty()) return;
        // 随机模式：按实际收听历史逐级回退；历史用尽才退回列表顺序
        if (loopMode == 2 && !shuffleHistory.isEmpty()) {
            int h = shuffleHistory.remove(shuffleHistory.size() - 1);
            while (!shuffleHistory.isEmpty() && h == current)
                h = shuffleHistory.remove(shuffleHistory.size() - 1);
            play(h, false);
            return;
        }
        int idx = current - 1; if (idx < 0) idx = songs.size() - 1;
        play(idx);
    }

    // ============ 菜单 / 抽屉 ============
    private void toggleMenu() {
        if (menuOpen) closeMenu(); else openMenu();
    }
    private void openMenu() {
        menuOpen = true;
        controlBar.setVisibility(View.GONE);
        btnDown.setVisibility(View.GONE);
        pullMenu.setVisibility(View.VISIBLE);
        Animation a = new AlphaAnimation(0f, 1f); a.setDuration(200);
        pullMenu.startAnimation(a);
        armIdleBack();
    }
    private void closeMenu() {
        menuOpen = false;
        if (drawerOpen) closeDrawer();
        Animation a = new AlphaAnimation(1f, 0f); a.setDuration(180);
        a.setAnimationListener(new Animation.AnimationListener() {
            @Override public void onAnimationStart(Animation a) {}
            @Override public void onAnimationRepeat(Animation a) {}
            @Override public void onAnimationEnd(Animation a) {
                pullMenu.setVisibility(View.GONE);
                controlBar.setVisibility(View.VISIBLE);
                btnDown.setVisibility(View.VISIBLE);
            }
        });
        pullMenu.startAnimation(a);
        armIdleBack(); // 三个标志都为 false 时内部会取消计时
    }
    private void toggleDrawer() {
        if (drawerOpen) closeDrawer(); else openDrawer();
    }
    private void openDrawer() {
        drawerOpen = true;
        PlaylistDrawer d = drawer();
        updateDrawerData(current);
        d.setVisibility(View.VISIBLE);
        Animation a = new AlphaAnimation(0f, 1f); a.setDuration(180);
        d.startAnimation(a);
        armIdleBack();
    }
    private void closeDrawer() {
        drawerOpen = false;
        if (drawer != null) drawer.setVisibility(View.GONE);
        armIdleBack();
    }

    // ============ 媒体库入口与联动 ============
    private void openLibrary() {
        libraryOpen = true;
        MediaLibraryView lib = library();
        updateLibraryData();
        lib.setVisibility(View.VISIBLE);
        Animation a = new AlphaAnimation(0f, 1f);
        a.setDuration(180);
        lib.startAnimation(a);
        armIdleBack();
    }
    /** 长按大拇指直达媒体库指定维度（6=喜欢 / 7=不喜欢） */
    private void openLibraryAtDim(int dimIdx) {
        openLibrary();
        if (library != null) library.selectDim(dimIdx);
    }
    private void closeLibrary() {
        if (!libraryOpen) return;
        libraryOpen = false;
        if (library != null) library.setVisibility(View.GONE);
        armIdleBack();
    }
    /** 从媒体库播放：把当前上下文队列替换为媒体库结果，下一曲/上一曲沿用该队列 */
    void playFromLibrary(List<Song> queue, int idx) {
        if (queue == null || queue.isEmpty()) return;
        songs.clear();
        songs.addAll(queue);
        shuffleHistory.clear(); // 队列已替换，旧索引失效
        play(idx);
        closeLibrary();
    }
    boolean isCurrent(Song s) {
        if (s == null || current < 0 || current >= songs.size()) return false;
        Song c = songs.get(current);
        return c.uri != null ? c.uri.equals(s.uri) : c.id == s.id;
    }

    @Override public void onBackPressed() {
        if (libraryOpen) {
            if (library().canGoBack()) library().goBack();
            else closeLibrary();
        } else if (drawerOpen) closeDrawer();
        else if (menuOpen) closeMenu();
        else super.onBackPressed();
    }

    /** 任何触摸/按键/轨迹球交互都重置空闲返回计时（系统统一钩子） */
    @Override public void onUserInteraction() {
        super.onUserInteraction();
        armIdleBack();
    }

    /** 抽屉"失焦"处理：触摸/点击抽屉以外区域，或窗口失去焦点时自动收起；并处理横滑快进/快退（v1.9.159） */
    @Override public boolean dispatchTouchEvent(MotionEvent ev) {
        final int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            boolean overlayOpen = drawerOpen || menuOpen || libraryOpen;
            if (drawerOpen) {
                float x = ev.getRawX(), y = ev.getRawY();
                int[] loc = new int[2];
                PlaylistDrawer d = drawer();
                d.getLocationOnScreen(loc);
                boolean inDrawer = x >= loc[0] && x <= loc[0] + d.getWidth()
                        && y >= loc[1] && y <= loc[1] + d.getHeight();
                if (!inDrawer) closeDrawer();
            }
            seekCandidate = false;
            seekDragging = false;
            if (!overlayOpen) beginSeekCandidate(ev);
        } else if (action == MotionEvent.ACTION_POINTER_DOWN) {
            if (seekDragging) { cancelSeekGesture(true); return true; }
            seekCandidate = false;
        } else if (action == MotionEvent.ACTION_MOVE && seekCandidate) {
            float dx = ev.getRawX() - seekDownX;
            float dy = ev.getRawY() - seekDownY;
            if (!seekDragging) {
                float slop = SEEK_SLOP_DP * dp;
                if (dx * dx + dy * dy < slop * slop) return super.dispatchTouchEvent(ev);
                if (Math.abs(dx) > Math.abs(dy)) {
                    beginSeekDrag(ev);
                    return true;
                }
                seekCandidate = false; // 竖向滑动：放弃手势，交给原有逻辑
                return super.dispatchTouchEvent(ev);
            }
            updateSeekPreview(ev.getRawX());
            return true;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (seekDragging) {
                if (action == MotionEvent.ACTION_UP) finishSeekGesture();
                else cancelSeekGesture(true);
                return true;
            }
            seekCandidate = false;
        }
        return super.dispatchTouchEvent(ev);
    }

    // ============ v1.9.159：主界面横滑快进/快退实现 ============
    private boolean hitView(View v, float rawX, float rawY) {
        if (v == null || v.getVisibility() != View.VISIBLE || v.getWidth() <= 0) return false;
        int[] loc = new int[2];
        v.getLocationOnScreen(loc);
        return rawX >= loc[0] && rawX <= loc[0] + v.getWidth()
                && rawY >= loc[1] && rawY <= loc[1] + v.getHeight();
    }

    private void beginSeekCandidate(MotionEvent ev) {
        seekCandidate = false;
        if (drawerOpen || menuOpen || libraryOpen || userImporting) return;
        if (scanProgressDialog != null && scanProgressDialog.isShowing()) return;
        if (player == null || current < 0) return;
        float x = ev.getRawX(), y = ev.getRawY();
        if (hitView(controlBar, x, y) || hitView(btnDown, x, y)) return; // 控件区域不触发手势
        int pos, dur;
        try { pos = player.getCurrentPosition(); dur = player.getDuration(); } catch (Exception e) { return; }
        if (dur <= 0 || pos < 0) return; // 未就绪/时长未知不触发
        if (pos > dur) pos = dur;
        seekStartPos = pos;
        seekTargetPos = pos;
        seekDuration = dur;
        seekDownX = x;
        seekDownY = y;
        seekCandidate = true;
    }

    private void beginSeekDrag(MotionEvent ev) {
        seekDragging = true;
        // 子控件已收到 DOWN：补发 CANCEL，避免抬手时误触发点击
        MotionEvent cancel = MotionEvent.obtain(ev);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(cancel);
        cancel.recycle();
        showSeekHud();
        updateSeekPreview(ev.getRawX());
    }

    private void updateSeekPreview(float rawX) {
        if (seekDuration <= 0) return;
        float dx = rawX - seekDownX;
        long delta = (long) ((dx / (float) Math.max(1, W)) * SEEK_FULL_SWIPE_MS);
        int target = seekStartPos + (int) delta;
        if (target < 0) target = 0;
        if (target > seekDuration) target = seekDuration;
        seekTargetPos = target;
        if (circleCover != null) circleCover.setProgressImmediate((float) target / seekDuration);
        if (seekHud != null) seekHud.update(target - seekStartPos, target, seekDuration);
    }

    private void finishSeekGesture() {
        int target = seekTargetPos, dur = seekDuration;
        seekCandidate = false;
        seekDragging = false;
        boolean seeked = false;
        if (player != null && dur > 0) {
            try { player.seekTo(target); seeked = true; } catch (Exception ignored) { }
        }
        if (seeked) seekSettleUntil = SystemClock.uptimeMillis() + 350L;
        if (circleCover != null && dur > 0) {
            circleCover.setProgressImmediate((float) target / dur);
            circleCover.resumeProgress();
        }
        hideSeekHud();
        if (lyricView != null) lyricView.updateTime(target);
        setTimeText(target, dur);
    }

    /** 取消在途手势：restore=true 时把唱片/进度恢复到手势前位置 */
    private void cancelSeekGesture(boolean restore) {
        boolean wasDragging = seekDragging;
        int start = seekStartPos, dur = seekDuration;
        seekCandidate = false;
        seekDragging = false;
        if (!wasDragging) return;
        if (restore && circleCover != null && dur > 0) {
            circleCover.setProgressImmediate((float) start / dur);
            circleCover.resumeProgress();
        }
        hideSeekHud();
    }

    private void showSeekHud() {
        if (seekHud == null) return;
        seekHud.animate().cancel();
        seekHud.setAlpha(1f);
        seekHud.setVisibility(View.VISIBLE);
    }

    private void hideSeekHud() {
        if (seekHud == null) return;
        seekHud.animate().cancel();
        seekHud.animate().alpha(0f).setDuration(180L).withEndAction(new Runnable() {
            @Override public void run() {
                if (seekHud != null && !seekDragging) seekHud.setVisibility(View.GONE);
            }
        }).start();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus && drawerOpen) closeDrawer();
    }

    // ============ 切歌渐亮：遮罩 0.85→0，5 秒 ease-out ============
    /** 新歌背景就绪时调用：先压暗再逐帧提亮。用 postDelayed 而非 ViewPropertyAnimator，
     *  避免后台 post 回 UI 线程时动画不推进、alpha 卡死。 */
    private void armBgBrighten() {
        if (bgBrightScrim == null) return;
        if (bgBrightTick != null) handler.removeCallbacks(bgBrightTick);
        bgBrightScrim.setAlpha(BG_BRIGHT_START);
        final long t0 = System.currentTimeMillis();
        bgBrightTick = new Runnable() {
            @Override public void run() {
                float t = Math.min(1f, (System.currentTimeMillis() - t0) / (float) BG_BRIGHT_MS);
                float e = 1f - (1f - t) * (1f - t); // ease-out
                bgBrightScrim.setAlpha(BG_BRIGHT_START * (1f - e));
                if (t < 1f) handler.postDelayed(this, 33L); // ~30fps，背景渐变足够
                else bgBrightTick = null;
            }
        };
        handler.postDelayed(bgBrightTick, 33L);
    }

    // ============ 模糊背景（后台线程计算） ============
    private Bitmap makeBlurBitmap(Bitmap src) {
        try {
            int w = 240, h = 135;
            Bitmap small = Bitmap.createScaledBitmap(src, w, h, false);
            small = boxBlur(small, 16);
            small = boxBlur(small, 16);
            Paint p = new Paint();
            android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
            cm.setSaturation(1.1f);
            p.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
            Bitmap out = Bitmap.createBitmap(small.getWidth(), small.getHeight(), Bitmap.Config.ARGB_8888);
            android.graphics.Canvas cv = new android.graphics.Canvas(out);
            cv.drawBitmap(small, 0, 0, p);
            return out;
        } catch (Throwable t) { return null; }
    }
    private Bitmap boxBlur(Bitmap src, int r) {
        int w = src.getWidth(), h = src.getHeight();
        int[] pix = new int[w*h];
        src.getPixels(pix, 0, w, 0, 0, w, h);
        pix = blurH(pix, w, h, r);
        pix = blurV(pix, w, h, r);
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(pix, 0, w, 0, 0, w, h);
        return out;
    }
    private int[] blurH(int[] src, int w, int h, int r) {
        int[] tmp = new int[src.length];
        for (int y = 0; y < h; y++) {
            int sr=0,sg=0,sb=0,row=y*w;
            for (int i=-r;i<=r;i++){int c=src[row+Math.min(w-1,Math.max(0,i))];sr+=(c>>16)&255;sg+=(c>>8)&255;sb+=c&255;}
            int d=2*r+1;
            for (int x=0;x<w;x++){
                tmp[row+x]=0xFF000000|((sr/d)<<16)|((sg/d)<<8)|(sb/d);
                int o=src[row+Math.min(w-1,Math.max(0,x-r))], nn=src[row+Math.min(w-1,Math.max(0,x+r+1))];
                sr+=((nn>>16)&255)-((o>>16)&255); sg+=((nn>>8)&255)-((o>>8)&255); sb+=(nn&255)-(o&255);
            }
        }
        return tmp;
    }
    private int[] blurV(int[] src, int w, int h, int r) {
        int[] tmp = new int[src.length];
        int d=2*r+1;
        for (int x=0;x<w;x++){
            int sr=0,sg=0,sb=0;
            for (int i=-r;i<=r;i++){int c=src[Math.min(h-1,Math.max(0,i))*w+x];sr+=(c>>16)&255;sg+=(c>>8)&255;sb+=c&255;}
            for (int y=0;y<h;y++){
                tmp[y*w+x]=0xFF000000|((sr/d)<<16)|((sg/d)<<8)|(sb/d);
                int o=src[Math.min(h-1,Math.max(0,y-r))*w+x], nn=src[Math.min(h-1,Math.max(0,y+r+1))*w+x];
                sr+=((nn>>16)&255)-((o>>16)&255); sg+=((nn>>8)&255)-((o>>8)&255); sb+=(nn&255)-(o&255);
            }
        }
        return tmp;
    }

    /** 只显示剩余时长（无负号），弱化视觉焦点；时长未知时整行隐藏 */
    private void setTimeText(long pos, long dur) {
        if (!SHOW_COUNTDOWN) {
            // 隐藏但保留占位，避免唱片下方布局跳动；恢复显示只需把 SHOW_COUNTDOWN 改为 true
            timeText.setVisibility(View.INVISIBLE);
            return;
        }
        if (dur <= 0) {
            timeText.setVisibility(View.GONE);
            return;
        }
        timeText.setVisibility(View.VISIBLE);
        long remain = dur - pos;
        if (remain < 0) remain = 0;
        timeText.setText(fmt(remain));
    }

    @Override protected void onResume() {
        super.onResume();
        // 前台每 2 分钟刷新一次：SAF 目录没有可靠的变化通知，只能轮询
        handler.removeCallbacks(periodicScan);
        handler.postDelayed(periodicScan, PERIODIC_SCAN_MS);
        // 从后台回来时补扫一次，但跳过刚扫描完的重复请求
        long last = Math.max(store.lastScanTime(), lastScanStartMs);
        if (hasPermission() && System.currentTimeMillis() - last > RECENT_SCAN_MS) {
            handler.removeCallbacks(changeScan);
            changeScanBaseline = scanCount;
            handler.postDelayed(changeScan, 800);
        }
        armIdleBack(); // 回前台：若停在交互界面则重新开始 10 秒计时
    }

    @Override protected void onPause() {
        cancelSeekGesture(true); // 退后台/来电/弹窗打断时取消手势预览
        // 退到后台/被中断时立即落盘当前曲目与进度（apply 异步但不阻塞，进程存活期内即写即持久）
        if (current >= 0 && current < songs.size() && player != null) {
            try { saveNowPlaying(songs.get(current), player.getCurrentPosition()); }
            catch (Exception ignored) { }
        }
        handler.removeCallbacks(periodicScan);
        handler.removeCallbacks(changeScan);
        disarmIdleBack(); // 后台期间不计时，避免回来发现界面已被收起
        super.onPause();
    }

    @Override protected void onDestroy() {
        dismissScanProgress(); // 防止扫描中退出导致对话框窗口泄漏
        if (current >= 0 && current < songs.size() && player != null) {
            try { saveNowPlaying(songs.get(current), player.getCurrentPosition()); }
            catch (Exception ignored) { }
        }
        handler.removeCallbacks(ticker);
        handler.removeCallbacks(periodicScan);
        handler.removeCallbacks(changeScan);
        if (bgBrightTick != null) { handler.removeCallbacks(bgBrightTick); bgBrightTick = null; }
        disarmIdleBack();
        unregisterMediaObserver();
        playToken++;
        visualToken++;
        circleCover.setSpinning(false);
        if (spectrum != null) spectrum.destroy();
        if (mediaSession != null) { mediaSession.setActive(false); mediaSession.release(); }
        if (player != null) { try { player.stop(); } catch (Exception ignored) {} player.release(); }
        super.onDestroy();
    }

    /** v1.9.159：横滑快进/快退浮层（圆角深色卡片 + 双箭头 + 主文案 + 目标时间） */
    private class SeekHudView extends View {
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Path triPath = new Path();
        private final float density;
        private String mainText = "";
        private String subText = "";
        private boolean forward = true;

        SeekHudView(MainActivity c) {
            super(c);
            density = c.dp;
            bgPaint.setColor(0xD60C0E16);
            bgPaint.setStyle(Paint.Style.FILL);
        }

        void update(int deltaMs, int targetMs, int durMs) {
            forward = deltaMs >= 0;
            int sec = Math.max(0, Math.round(Math.abs(deltaMs) / 1000f));
            mainText = (forward ? "快进 +" : "快退 -") + sec + "s";
            subText = "目标 " + MainActivity.fmt(targetMs) + "  /  " + MainActivity.fmt(durMs);
            invalidate();
        }

        private void drawTri(Canvas c, float cx, float cy, float t, boolean right) {
            triPath.reset();
            float hw = t * 0.42f, hh = t * 0.5f;
            if (right) {
                triPath.moveTo(cx - hw, cy - hh);
                triPath.lineTo(cx - hw, cy + hh);
                triPath.lineTo(cx + hw, cy);
            } else {
                triPath.moveTo(cx + hw, cy - hh);
                triPath.lineTo(cx + hw, cy + hh);
                triPath.lineTo(cx - hw, cy);
            }
            triPath.close();
            c.drawPath(triPath, fgPaint);
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float r = h * 0.24f;
            rect.set(0f, 0f, w, h);
            canvas.drawRoundRect(rect, r, r, bgPaint);

            // 细描边
            fgPaint.setStyle(Paint.Style.STROKE);
            fgPaint.setStrokeWidth(1.5f * density);
            fgPaint.setColor(0x24FFFFFF);
            canvas.drawRoundRect(rect, r, r, fgPaint);
            fgPaint.setStyle(Paint.Style.FILL);

            // 左侧圆形图标底 + 双三角
            float icx = h * 0.48f, icy = h * 0.5f, ir = h * 0.31f;
            fgPaint.setColor(0x1AFFFFFF);
            canvas.drawCircle(icx, icy, ir, fgPaint);
            fgPaint.setColor(0xF0FFFFFF);
            float t = h * 0.21f;
            drawTri(canvas, icx - h * 0.085f, icy, t, forward);
            drawTri(canvas, icx + h * 0.085f, icy, t, forward);

            // 主文案：快进 +15s / 快退 -10s
            fgPaint.setTypeface(Typeface.DEFAULT_BOLD);
            fgPaint.setTextSize(h * 0.30f);
            fgPaint.setColor(0xF5FFFFFF);
            canvas.drawText(mainText, h * 0.97f, h * 0.45f, fgPaint);

            // 次文案：目标 01:53  /  03:45
            fgPaint.setTypeface(Typeface.DEFAULT);
            fgPaint.setTextSize(h * 0.18f);
            fgPaint.setColor(0xAFFFFFFF);
            canvas.drawText(subText, h * 0.97f, h * 0.77f, fgPaint);

            // 右侧方向指示箭头
            float ax0 = w - h * 1.40f, ax1 = w - h * 0.40f, ay = h * 0.5f;
            fgPaint.setStyle(Paint.Style.STROKE);
            fgPaint.setStrokeWidth(Math.max(1.5f * density, h * 0.022f));
            fgPaint.setStrokeCap(Paint.Cap.ROUND);
            fgPaint.setColor(0x46FFFFFF);
            canvas.drawLine(ax0, ay, ax1, ay, fgPaint);
            float ah = h * 0.10f;
            if (forward) {
                canvas.drawLine(ax1, ay, ax1 - ah * 0.7f, ay - ah * 0.55f, fgPaint);
                canvas.drawLine(ax1, ay, ax1 - ah * 0.7f, ay + ah * 0.55f, fgPaint);
            } else {
                canvas.drawLine(ax0, ay, ax0 + ah * 0.7f, ay - ah * 0.55f, fgPaint);
                canvas.drawLine(ax0, ay, ax0 + ah * 0.7f, ay + ah * 0.55f, fgPaint);
            }
            fgPaint.setStyle(Paint.Style.FILL);
        }
    }

}
