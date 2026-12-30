package com.pandamp.music;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

/**
 * 圆形专辑封面 + 外圈白色圆圈 + 暖白进度弧
 * 播放时封面像唱片一样旋转，转速=360°/曲目时长，每首歌刚好转一周；
 * 暂停时原地停住；外圈白色圆圈与进度弧不跟随旋转。
 */
public class CircleCoverView extends View {
    /** 外圈（白圈 + 进度弧）显示开关：false=整个隐藏，改 true 即恢复 */
    private static final boolean SHOW_OUTER_RING = false;
    /** 引导圆点显示开关：false=隐藏（保留绘制代码，改 true 即恢复） */
    private static final boolean SHOW_GUIDE_DOT = false;
    /** 唱针显示开关：false=隐藏（保留绘制与动画代码，改 true 即恢复） */
    private static final boolean SHOW_TONEARM = true;
    private static final float SNAP_THRESHOLD = 0.03f; // 偏差超过 3% 才瞬移校正(切歌/跳播)
    private Paint coverPaint, ringPaint, arcPaint, glowPaint, dotPaint;
    private Paint groovePaint, grooveDarkPaint, vignettePaint, hubPaint, hubRingPaint;
    private Paint tonearmPaint, tonearmPivotPaint, tonearmHubPaint, tonearmHeadPaint;
    private Paint tonearmShadowPaint, tonearmGlowPaint;
    private Paint tonearmCablePaint, tonearmPlugPaint, tonearmPlugLinePaint, tonearmRingPaint;
    private final Path tonearmPath = new Path();
    private final RectF tonearmShadowRect = new RectF();
    // 真实唱机两种「离盘」方式：cue=垂直悬停(暂停，水平 θ 不变)；park=回臂到盘外臂托(切歌/停止)
    private float tonearmCue = 0f;          // 0=针头贴沟纹，1=cue 垂直悬起
    private float tonearmCueTarget = 0f;
    private float tonearmPark = 0f;         // 0=盘面轨迹，1=盘外臂托
    private float tonearmParkTarget = 0f;
    private float tonearmFlash = 0f;        // 落针瞬间短促闪烁 0-1
    private long tonearmFlashStart = 0L;
    private boolean tonearmAnimating = false;
    private long tonearmLastTick = 0L;
    private final Runnable tonearmTick = new Runnable() {
        @Override public void run() {
            if (!tonearmAnimating) return;
            long now = SystemClock.uptimeMillis();
            long dt = tonearmLastTick == 0L ? 16L : Math.min(64L, now - tonearmLastTick);
            tonearmLastTick = now;
            float cueStep = dt / 180f;      // cue 抬落约 180ms
            float parkStep = dt / 280f;     // 回臂/落针幅度大，约 280ms
            if (tonearmCue < tonearmCueTarget) tonearmCue = Math.min(tonearmCueTarget, tonearmCue + cueStep);
            else if (tonearmCue > tonearmCueTarget) tonearmCue = Math.max(tonearmCueTarget, tonearmCue - cueStep);
            if (tonearmPark < tonearmParkTarget) tonearmPark = Math.min(tonearmParkTarget, tonearmPark + parkStep);
            else if (tonearmPark > tonearmParkTarget) tonearmPark = Math.max(tonearmParkTarget, tonearmPark - parkStep);
            // 落针闪烁：独立 220ms 时间脉冲，避免被 park 动画的基础红光上升掩盖
            if (tonearmFlashStart > 0L) {
                long fe = now - tonearmFlashStart;
                if (fe >= 220L) {
                    tonearmFlash = 0f;
                    tonearmFlashStart = 0L;
                } else {
                    float ph = fe / 220f;
                    tonearmFlash = Math.max(0f, 1f - Math.abs(ph - 0.30f) / 0.30f);
                }
            }
            invalidate();
            if (tonearmCue == tonearmCueTarget && tonearmPark == tonearmParkTarget && tonearmFlashStart == 0L) {
                tonearmAnimating = false;
                tonearmLastTick = 0L;
            } else {
                postOnAnimation(this);
            }
        }
    };
    private AudioSpectrum spectrum;
    private float pulse = 0f;             // 低频能量平滑值，驱动轴孔微脉冲
    private Bitmap cover;
    private BitmapShader shader;
    private final Matrix shaderMatrix = new Matrix();
    private final RectF ringRect = new RectF();
    private float progress = 0f;          // 外部给的目标进度(150ms 采样一次，有抖动)
    private float displayProgress = 0f;   // 实际绘制用：按帧匀速推进，静扫不抖
    private float progressPerMs = 0f;     // 每毫秒进度增量 = 1/时长
    private float rotation = 0f;
    private boolean spinning = false;
    private boolean progressLocked = false; // v1.9.159：手势快进/快退预览期间冻结自动推进，按目标进度即时旋转
    private long lastTick = 0L;
    private final int accent = 0xFFFFF4DC; // 奶油白：与控制栏图标同一暖色体系
    private final Runnable spinTick = new Runnable() {
        @Override public void run() {
            if (!spinning) return;
            long now = SystemClock.uptimeMillis();
            if (lastTick > 0L) {
                long dt = now - lastTick;
                if (!progressLocked) {
                    // 转速由曲目长度决定：每首歌刚好转一周（进度 0→1 对应 0°→360°）
                    rotation = 360f * displayProgress;
                    // 进度按墙钟匀速推进，不直接跟随 getCurrentPosition 的跳变
                    if (progressPerMs > 0f) {
                        displayProgress += dt * progressPerMs;
                        float diff = progress - displayProgress;
                        // 缓慢跟随目标消除长期漂移，但不引入 150ms 采样的进退抖动
                        if (Math.abs(diff) > 0.0005f) displayProgress += diff * 0.01f;
                        if (displayProgress < 0f) displayProgress = 0f;
                        if (displayProgress > 1f) displayProgress = 1f;
                    }
                }
                // 轴孔脉冲：取低频段能量，缓慢跟随；暂停时本回调停止，能量自然定格
                if (spectrum != null) {
                    spectrum.update(now);
                    float[] lv = spectrum.levels();
                    float bass = (lv[0] + lv[1] + lv[2] + lv[3]) * 0.25f;
                    pulse += (bass - pulse) * 0.12f;
                }
                invalidate();
            }
            lastTick = now;
            postOnAnimation(this);
        }
    };

    public CircleCoverView(Context c) { super(c); init(c); }
    public CircleCoverView(Context c, AttributeSet a) { super(c, a); init(c); }

    private void init(Context c) {
        coverPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setColor(0x33FFFFFF);
        arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setColor(accent);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);
        glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        dotPaint.setColor(Color.WHITE);
        groovePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        groovePaint.setStyle(Paint.Style.STROKE);
        groovePaint.setColor(0x24FFFFFF); // 14% 白：亮沟纹
        grooveDarkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        grooveDarkPaint.setStyle(Paint.Style.STROKE);
        grooveDarkPaint.setColor(0x24000000); // 14% 黑：暗沟纹，明暗交替才能在复杂封面上看见
        vignettePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        hubPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        hubPaint.setColor(0xEE151515);   // 轴孔：深色底
        hubRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        hubRingPaint.setStyle(Paint.Style.STROKE);
        hubRingPaint.setColor(accent);
        tonearmPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        tonearmPaint.setStyle(Paint.Style.STROKE);
        tonearmPaint.setStrokeCap(Paint.Cap.ROUND);
        tonearmPivotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        tonearmPivotPaint.setColor(0x99FFFFFF);
        tonearmHubPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        tonearmHubPaint.setColor(accent);
        tonearmHeadPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        tonearmShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        tonearmGlowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        // 借鉴参考图：臂尾线缆 + 末端插头 + 支点同心环（唱臂结构与落针逻辑不变）
        tonearmCablePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        tonearmCablePaint.setStyle(Paint.Style.STROKE);
        tonearmCablePaint.setStrokeCap(Paint.Cap.ROUND);
        tonearmCablePaint.setColor(0xAA2B2B2B);
        tonearmPlugPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        tonearmPlugPaint.setColor(0xFFB9BCC0);
        tonearmPlugLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        tonearmPlugLinePaint.setStyle(Paint.Style.STROKE);
        tonearmPlugLinePaint.setColor(0x66FFFFFF);
        tonearmRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        tonearmRingPaint.setStyle(Paint.Style.STROKE);
        tonearmRingPaint.setColor(0x66FFFFFF); // 支点同心环保持暖白，不随背景变
        setDefaultCover();
    }

    /** 绑定频谱数据源（真实 FFT 或降级伪频谱），驱动轴孔脉冲 */
    public void bindSpectrum(AudioSpectrum s) {
        spectrum = s;
        invalidate();
    }

    /** 线缆颜色随当前封面/模糊背景主色变化：55% 主色 + 45% 深灰基底，
     *  亮度钳制到中低区间避免消失或过曝；插头浅环直接用主色点缀。 */
    public void setCableColor(int accent) {
        int ar = Color.red(accent), ag = Color.green(accent), ab = Color.blue(accent);
        int base = 0x2B;
        int r = clampCable((ar * 55 + base * 45) / 100);
        int g = clampCable((ag * 55 + base * 45) / 100);
        int b = clampCable((ab * 55 + base * 45) / 100);
        tonearmCablePaint.setColor(Color.argb(0xAA, r, g, b));
        tonearmPlugLinePaint.setColor(Color.argb(0x99, ar, ag, ab));
        invalidate();
    }
    private static int clampCable(int v) { return v < 40 ? 40 : (v > 160 ? 160 : v); }

    private Runnable entryTick;

    /** 切歌落针：封面从 0.96 倍 + 透明淡入，250ms；由封面/背景就绪后调用，确保淡入的是新内容。
     *  用 postDelayed 逐帧驱动而非 ViewPropertyAnimator：后者在后台回调 post 回 UI 线程的时机下偶发不推进，alpha 卡在 0。 */
    public void playEntryAnimation() {
        if (entryTick != null) removeCallbacks(entryTick);
        animate().cancel();
        setScaleX(0.96f);
        setScaleY(0.96f);
        setAlpha(0f);
        final long t0 = System.currentTimeMillis();
        entryTick = new Runnable() {
            @Override public void run() {
                float t = Math.min(1f, (System.currentTimeMillis() - t0) / 250f);
                float e = 1f - (1f - t) * (1f - t); // DecelerateInterpolator 等效
                setAlpha(e);
                float s = 0.96f + 0.04f * e;
                setScaleX(s); setScaleY(s);
                if (t < 1f) postDelayed(this, 16L);
            }
        };
        postDelayed(entryTick, 16L);
    }

    /** 唱臂瞬时回臂到盘外臂托：切歌瞬间即时反馈，不等封面解码（onPrepared 后再 setSpinning 扫回引入槽） */
    public void cueTonearm() {
        if (SHOW_TONEARM) {
            tonearmPark = 1f;
            tonearmParkTarget = 1f;
            tonearmCue = 0f;
            tonearmCueTarget = 0f;
            invalidate();
        }
    }

    public void setDefaultCover() {
        setCoverBitmap(BitmapFactory.decodeResource(getResources(), R.drawable.demo_album));
    }

    public void setCoverBitmap(Bitmap b) {
        if (b == null) return;
        cover = b;
        shader = new BitmapShader(cover, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
        coverPaint.setShader(shader);
        invalidate();
    }

    public void setDuration(long durMs) {
        progressPerMs = durMs > 0 ? (1f / durMs) : 0f;
    }

    public void setProgress(float p) {
        progressLocked = false; // 常规进度更新（含切歌/恢复）解除手势预览锁定
        progress = Math.max(0f, Math.min(1f, p));
        // 只在切歌/跳播等大偏差时瞬时对齐；小抖动交给匀速扫描吸收
        if (Math.abs(progress - displayProgress) > SNAP_THRESHOLD) {
            displayProgress = progress;
            rotation = 360f * displayProgress;
        }
        invalidate();
    }

    /** v1.9.159：手势快进/快退预览，立刻把唱片转到目标进度并锁定角度（暂停时也生效） */
    public void setProgressImmediate(float p) {
        progressLocked = true;
        progress = Math.max(0f, Math.min(1f, p));
        displayProgress = progress;
        rotation = 360f * displayProgress;
        invalidate();
    }

    /** v1.9.159：松手提交 seek 后恢复常规进度跟随 */
    public void resumeProgress() {
        progressLocked = false;
        lastTick = 0L;
    }

    /**
     * 播放：唱片旋转 + 唱头落回沟纹（若停在臂托，则从臂托扫回引入槽）；
     * 暂停：停在当前角度 + cue 垂直悬起（水平位置不变，不摆出盘面）。
     */
    public void setSpinning(boolean on) {
        if (spinning == on) return;
        spinning = on;
        if (on) {
            lastTick = 0L;
            postOnAnimation(spinTick);
            // 仅从臂托落针才闪；暂停后 cue 落回沟纹不闪
            if (SHOW_TONEARM && tonearmPark > 0.5f) {
                tonearmFlashStart = SystemClock.uptimeMillis();
                tonearmFlash = 0f;
            }
        } else {
            removeCallbacks(spinTick);
        }
        if (SHOW_TONEARM) setTonearmTargets(on ? 0f : 1f, 0f);
    }

    private void setTonearmTargets(float cueTarget, float parkTarget) {
        tonearmCueTarget = cueTarget;
        tonearmParkTarget = parkTarget;
        if (!tonearmAnimating) {
            tonearmAnimating = true;
            tonearmLastTick = 0L;
            postOnAnimation(tonearmTick);
        }
    }

    /**
     * 唱针：真实唱机俯视结构——支点在盘心右后外侧，刚性唱臂长度恒定。
     * 播放/暂停只切换 cue（垂直悬停，水平位置不变）；切歌/停止才回臂到盘外臂托，
     * 落针时从臂托扫回引入槽，再随进度沿圆弧向导出槽推进。
     */
    private void drawTonearm(Canvas canvas, float cx, float cy, float r, float density) {
        // 支点：右后（俯视右上）外侧，距盘心约 1.09r；臂长/支点距 ≈ 1.07，与真实唱臂比例一致
        float pivotX = cx + r * 0.90f;
        float pivotY = cy - r * 0.62f;
        // 播放轨迹：θ=97° 落在引入槽 0.93r，θ=125° 落在导出槽 0.41r，由 displayProgress 插值
        float playTheta = 97.0f + 28.0f * displayProgress;
        // 臂托（park）：盘外固定停放角 83°，针头距盘心约 1.18r，仍在 View 内
        final float parkTheta = 83.0f;
        double theta = Math.toRadians(playTheta + (parkTheta - playTheta) * tonearmPark);
        float armLen = 1.17f * r;
        float tipX = pivotX + (float) (armLen * Math.cos(theta));
        float tipY = pivotY + (float) (armLen * Math.sin(theta));

        float dirX = tipX - pivotX, dirY = tipY - pivotY;
        float len = (float) Math.sqrt(dirX * dirX + dirY * dirY);
        float ux = dirX / len, uy = dirY / len;   // 臂轴向单位向量
        float nx = -uy, ny = ux;                  // 臂法向：S 弯与唱头壳用

        // cue 只做视觉上的「垂直悬起」：唱臂略淡，针头上移一点并在原位留淡阴影；θ 完全不变
        int armAlpha = (int) (205f - 25f * tonearmCue);
        tonearmPaint.setColor(Color.argb(armAlpha, 255, 255, 255));

        // 配重：支点反向的短粗段 + 末端圆柱，真实唱臂的视觉标志
        float cwX = pivotX - ux * 0.13f * armLen;
        float cwY = pivotY - uy * 0.13f * armLen;

        // 臂尾线缆 + 插头（借鉴参考图细节；朝上偏右走，始终在盘外，不遮封面）
        float cableLen = 0.12f * r;
        float cdx = 0.25f, cdy = -0.968f;              // 线缆方向：上偏右
        float cableEndX = cwX + cdx * cableLen;
        float cableEndY = cwY + cdy * cableLen;
        tonearmCablePaint.setStrokeWidth(2.1f * density);
        tonearmPath.reset();
        tonearmPath.moveTo(cwX, cwY);
        tonearmPath.quadTo(cwX + cdx * cableLen * 0.5f + nx * 0.012f * armLen,
                cwY + cdy * cableLen * 0.5f + ny * 0.012f * armLen,
                cableEndX, cableEndY);
        canvas.drawPath(tonearmPath, tonearmCablePaint);
        // 末端插头：小金属圆柱 + 两道浅色环，旋转对齐线缆方向
        float plugDeg = (float) Math.toDegrees(Math.atan2(cdy, cdx));
        canvas.save();
        canvas.rotate(plugDeg, cableEndX, cableEndY);
        float plugW = 6.2f * density, plugH = 3.4f * density;
        canvas.drawRect(cableEndX - plugW * 0.55f, cableEndY - plugH / 2f,
                cableEndX + plugW * 0.55f, cableEndY + plugH / 2f, tonearmPlugPaint);
        tonearmPlugLinePaint.setStrokeWidth(0.9f * density);
        canvas.drawLine(cableEndX + plugW * 0.12f, cableEndY - plugH / 2f,
                cableEndX + plugW * 0.12f, cableEndY + plugH / 2f, tonearmPlugLinePaint);
        canvas.drawLine(cableEndX + plugW * 0.38f, cableEndY - plugH / 2f,
                cableEndX + plugW * 0.38f, cableEndY + plugH / 2f, tonearmPlugLinePaint);
        canvas.restore();

        tonearmPaint.setStrokeWidth(5.5f * density);
        canvas.drawLine(pivotX, pivotY, cwX, cwY, tonearmPaint);
        canvas.drawCircle(cwX, cwY, 3.2f * density, tonearmPivotPaint);

        // 唱臂管：轻微 S 弯的细金属管，不是直杠（保持原版纯白观感，不叠加金属渐变）
        float bend = 0.045f * armLen;
        float midX = pivotX + dirX * 0.52f + nx * bend;
        float midY = pivotY + dirY * 0.52f + ny * bend;
        tonearmPath.reset();
        tonearmPath.moveTo(pivotX, pivotY);
        tonearmPath.quadTo(midX, midY, tipX, tipY);
        tonearmPaint.setStrokeWidth(3.4f * density);
        canvas.drawPath(tonearmPath, tonearmPaint);

        // 支点座：外盘 + 同心环 + 暖白轴心（同心环保持暖白，不随背景变）
        canvas.drawCircle(pivotX, pivotY, 7.5f * density, tonearmPivotPaint);
        tonearmRingPaint.setStrokeWidth(0.8f * density);
        canvas.drawCircle(pivotX, pivotY, 5.8f * density, tonearmRingPaint);
        canvas.drawCircle(pivotX, pivotY, 4.2f * density, tonearmRingPaint);
        canvas.drawCircle(pivotX, pivotY, 2.6f * density, tonearmHubPaint);

        // 唱头壳：针头处垂直于臂轴的短横杆（位置随臂走，不随 cue 上移）
        float hsX = tipX - ux * 3.0f * density;
        float hsY = tipY - uy * 3.0f * density;
        float hsHalf = 4.6f * density;
        tonearmPaint.setStrokeWidth(3.0f * density);
        canvas.drawLine(hsX - nx * hsHalf, hsY - ny * hsHalf,
                hsX + nx * hsHalf, hsY + ny * hsHalf, tonearmPaint);

        // cue 悬停：针头上移约 3dp，原位留一个淡椭圆阴影，用 2D 表现垂直抬起
        if (tonearmCue > 0.01f) {
            tonearmShadowRect.set(tipX - 5.2f * density, tipY + 1.0f * density,
                    tipX + 5.2f * density, tipY + 3.4f * density);
            tonearmShadowPaint.setColor(Color.argb((int) (70f * tonearmCue), 0, 0, 0));
            canvas.drawOval(tonearmShadowRect, tonearmShadowPaint);
        }
        float cueY = tipY - 3.2f * density * tonearmCue;

        // 针尖红光：只在唱头落针拾音时点亮，cue 悬停或回臂到臂托时衰减熄灭
        // pulse 是现成的低频能量，给红光一点轻微呼吸；暂停时 ticker 停，能量自然定格
        float glowAlpha = (1f - tonearmCue) * (1f - tonearmPark) * (0.85f + 0.15f * pulse);
        // 落针闪烁 C：独立 220ms 时间脉冲，峰值中心 alpha 更高，短促闪一下再回落常亮
        float flash = tonearmFlash;
        if (glowAlpha > 0.01f || flash > 0.01f) {
            float glowR = (13f + 10f * flash) * density;
            int centerA = Math.min(255, (int) (130f * glowAlpha + 210f * flash));
            int midA = Math.min(255, (int) (60f * glowAlpha + 90f * flash));
            tonearmGlowPaint.setShader(new RadialGradient(tipX, cueY, glowR,
                    new int[]{
                            Color.argb(centerA, 255, 36, 20),
                            Color.argb(midA, 255, 36, 20),
                            Color.argb(0, 255, 36, 20)
                    },
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawCircle(tipX, cueY, glowR, tonearmGlowPaint);
        }

        tonearmHeadPaint.setColor(Color.argb((int) (235f - 55f * tonearmCue), 255, 244, 220));
        canvas.drawCircle(tipX, cueY, 4.2f * density, tonearmHeadPaint);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float cx = w / 2f, cy = h / 2f;
        float density = getResources().getDisplayMetrics().density;

        // 封面圆：占 view 的 92%，留边给外圈
        float radius = w * 0.46f;
        if (shader != null) {
            float scale = (radius * 2f) / Math.min(cover.getWidth(), cover.getHeight());
            shaderMatrix.reset();
            shaderMatrix.setScale(scale, scale);
            shaderMatrix.postTranslate(cx - cover.getWidth() * scale / 2f,
                    cy - cover.getHeight() * scale / 2f);
            shaderMatrix.postRotate(rotation, cx, cy); // 唱片式旋转，只转封面不转进度环
            shader.setLocalMatrix(shaderMatrix);
            canvas.drawCircle(cx, cy, radius, coverPaint);
        }

        // 黑胶沟纹：明暗交替同心圆，叠在封面上随其旋转（同心圆旋转不可见，但强化唱片质感）
        groovePaint.setStrokeWidth(1.4f * density);
        grooveDarkPaint.setStrokeWidth(1.4f * density);
        float[] grooveR = {0.28f, 0.44f, 0.60f, 0.76f, 0.91f};
        for (int gi = 0; gi < grooveR.length; gi++) {
            canvas.drawCircle(cx, cy, radius * grooveR[gi], (gi % 2 == 0) ? groovePaint : grooveDarkPaint);
        }
        // 边缘内收的轻微渐晕，让封面像唱片区而非平贴图片
        vignettePaint.setShader(new RadialGradient(cx, cy, radius,
                new int[]{0x00000000, 0x00000000, 0x22000000},
                new float[]{0f, 0.78f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, radius, vignettePaint);

        // 中心轴孔：深色孔 + 暖白细环；半径与环亮度随低频能量微脉冲（±15% 以内）
        float hubR = Math.max(5f * density, radius * 0.045f) * (1f + pulse * 0.15f);
        canvas.drawCircle(cx, cy, hubR, hubPaint);
        hubRingPaint.setStrokeWidth(1.4f * density);
        hubRingPaint.setColor(Color.argb((int) (90 + 70 * pulse), 255, 244, 220));
        canvas.drawCircle(cx, cy, hubR + 1.6f * density, hubRingPaint);

        // 唱针：绘制在封面上方，不随封面旋转；播放/暂停通过 tonearmLift 控制抬落
        if (SHOW_TONEARM) drawTonearm(canvas, cx, cy, radius, density);

        // 外圈（白圈 + 进度弧）：默认整个隐藏，代码保留，SHOW_OUTER_RING 改 true 即恢复
        float ringRadius = radius + 3f * density;
        if (SHOW_OUTER_RING) {
            ringRect.set(cx - ringRadius, cy - ringRadius, cx + ringRadius, cy + ringRadius);
            ringPaint.setStrokeWidth(2.2f * density);
            ringPaint.setColor(0xFFFFFFFF); // 白色圆圈圈住 CD 封面（原为 20% 透明白）
            canvas.drawCircle(cx, cy, ringRadius, ringPaint);

            float sweep = 360f * displayProgress;
            arcPaint.setStrokeWidth(4f * density);
            if (displayProgress > 0.002f) canvas.drawArc(ringRect, -90f, sweep, false, arcPaint);
        }

        // 引导圆点：默认隐藏，保留绘制代码，SHOW_GUIDE_DOT 改 true 即恢复
        if (SHOW_GUIDE_DOT) {
            double ang = Math.toRadians(-90 + 360 * displayProgress);
            float px = cx + (float)(ringRadius * Math.cos(ang));
            float py = cy + (float)(ringRadius * Math.sin(ang));
            float glowR = 13f * density;
            glowPaint.setShader(new RadialGradient(px, py, glowR,
                    new int[]{0x88FFF4DC, 0x44FFF4DC, 0x00FFF4DC},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawCircle(px, py, glowR, glowPaint);
            dotPaint.setStyle(Paint.Style.FILL);
            canvas.drawCircle(px, py, 5.5f * density, dotPaint);
            dotPaint.setStyle(Paint.Style.STROKE);
            dotPaint.setColor(accent);
            dotPaint.setStrokeWidth(2f * density);
            canvas.drawCircle(px, py, 5.5f * density, dotPaint);
            dotPaint.setStyle(Paint.Style.FILL);
            dotPaint.setColor(Color.WHITE);
        }
    }
}
