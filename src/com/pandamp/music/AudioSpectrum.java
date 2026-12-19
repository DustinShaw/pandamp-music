package com.pandamp.music;

import android.media.audiofx.Visualizer;
import android.util.Log;

/**
 * 唱臂轴孔脉冲的数据源。
 *
 * A 主：Visualizer 绑定当前 MediaPlayer 会话，读取真实 FFT（音量/频率）。
 * C 降级：权限未授予 / 设备不支持时静默切换为伪频谱，不弹窗、不打断播放。
 *
 * 输出固定 BANDS 段能量（0~1），由 CircleCoverView 驱动轴孔脉冲。
 */
public class AudioSpectrum {
    /** 段数：band 0 = 低频，band BANDS-1 = 高频 */
    public static final int BANDS = 32;
    private static final String TAG = "AudioSpectrum";
    private static final double MAX_HZ = 12000.0;

    private final float[] levels = new float[BANDS];
    private final float[] peaks = new float[BANDS];
    private Visualizer visualizer;
    private boolean real = false;
    private boolean enabled = false;
    private int sessionId = 0;
    private long lastTick = 0L;

    private final Visualizer.OnDataCaptureListener capture = new Visualizer.OnDataCaptureListener() {
        @Override public void onWaveFormDataCapture(Visualizer v, byte[] waveform, int samplingRate) { }

        @Override public void onFftDataCapture(Visualizer v, byte[] fft, int samplingRate) {
            if (!enabled || !real) return;
            try { analyze(fft, samplingRate); } catch (Throwable ignored) { }
        }
    };

    public AudioSpectrum() {
        // 首次播放前的静态外形：低频略高、向右缓降，避免 0 高度一条线
        for (int i = 0; i < BANDS; i++)
            levels[i] = 0.24f * (float) Math.exp(-i / (double) BANDS * 1.8)
                    + 0.05f * (float) Math.sin(i * 0.6);
    }

    public float[] levels() { return levels; }
    public float[] peaks() { return peaks; }
    public boolean isReal() { return real; }
    public boolean isEnabled() { return enabled; }

    /** 绑定播放会话；任何异常都静默降级 */
    public synchronized void start(int sid) {
        if (enabled && sid == sessionId) return;
        enabled = true;
        sessionId = sid;
        releaseVisualizer();
        real = false;
        lastTick = 0L;
        Visualizer v = null;
        if (sid > 0) {
            try {
                v = new Visualizer(sid);
                int[] range = Visualizer.getCaptureSizeRange();
                int size = 1024;
                if (range != null && range.length == 2) {
                    if (size < range[0]) size = range[0];
                    if (size > range[1]) size = range[1];
                }
                try { v.setCaptureSize(size); } catch (Throwable ignored) { }
                // rate 单位是毫赫(mHz)：24000 ≈ 24 帧/秒。传 24 会变成 0.024Hz，几乎不回调
                int rate = 24000;
                try {
                    int maxRate = Visualizer.getMaxCaptureRate();
                    if (maxRate > 0 && rate > maxRate) rate = maxRate;
                } catch (Throwable ignored) { }
                v.setDataCaptureListener(capture, rate, false, true);
                v.setEnabled(true);
                visualizer = v;
                real = true;
                Log.d(TAG, "mode=real session=" + sid);
                return;
            } catch (Throwable t) {
                Log.d(TAG, "mode=fallback reason=" + t);
            }
        } else {
            Log.d(TAG, "mode=fallback reason=no-session");
        }
        if (v != null) {
            try { v.setEnabled(false); } catch (Throwable ignored) { }
            try { v.release(); } catch (Throwable ignored) { }
        }
        visualizer = null;
    }

    /** 暂停/切歌：释放采集但保留最后一帧能量 */
    public synchronized void stop() {
        enabled = false;
        releaseVisualizer();
    }

    public void destroy() {
        stop();
    }

    private void releaseVisualizer() {
        if (visualizer == null) return;
        try { visualizer.setEnabled(false); } catch (Throwable ignored) { }
        try { visualizer.release(); } catch (Throwable ignored) { }
        visualizer = null;
    }

    /** 每帧调用：真实模式下只推进峰值回落；降级模式下生成伪频谱。
     *  8ms 内重复调用自动跳过，避免同一帧重复计算。 */
    public void update(long now) {
        if (!enabled) return;
        if (lastTick > 0L && now - lastTick < 8L) return;
        long dt = lastTick == 0L ? 16L : Math.min(100L, now - lastTick);
        lastTick = now;
        if (!real) generateFallback(now);
        for (int i = 0; i < BANDS; i++) {
            float decay = 0.0018f * dt;
            float p = peaks[i] - decay;
            peaks[i] = p > levels[i] ? p : levels[i];
        }
    }

    /** 伪频谱：左低频强、右高频弱的自然包络 + 两个移动峰，与音量无关但形态真实 */
    private void generateFallback(long now) {
        double t = now / 1000.0;
        for (int i = 0; i < BANDS; i++) {
            double x = i / (double) (BANDS - 1); // 0=最左低频，1=最右高频
            double env = Math.exp(-x * 1.8);
            double center = 0.28 * (1.0 + Math.sin(t * 0.9));
            double hump = Math.exp(-Math.pow((x - center) / 0.28, 2.0));
            double w1 = 0.5 + 0.5 * Math.sin(t * 6.0 + x * 7.0);
            double w2 = 0.5 + 0.5 * Math.sin(t * 9.7 - x * 13.0);
            double target = 0.07 + env * (0.30 * w1 + 0.24 * w2)
                    + hump * 0.18 * (0.5 + 0.5 * Math.sin(t * 4.0));
            if (target > 1.0) target = 1.0;
            levels[i] += ((float) target - levels[i]) * 0.30f;
        }
    }

    /** 软限幅：0~0.75 原样通过，0.75 以上渐近 1.0 且保留梯度，避免多段同时硬 clamp 到 1.0 形成齐平 */
    private static double softLimit(double x) {
        if (x <= 0.75) return x;
        return 0.75 + 0.25 * (1.0 - Math.exp(-(x - 0.75) / 0.25));
    }

    /** 低频改用线性 bin 分组的起始柱号。
     *  根因：低频 band 0~3 的对数区间全部落在 bin 1..2（48kHz/1024 → 46.9Hz/bin），
     *  四根柱统计完全相同的 bin → 等高齐头，换刻度/调插值权重都无效。
     *  借鉴 TTPlayer：低频每柱对应一个独立 bin（3-bin 滑动平均保持平滑），高频才用对数分组。 */
    private static final int LOW_LINEAR_BANDS = 10;
    private static final double LOW_LINEAR_END_HZ = 469.0; // = bin10 × 46.88Hz，与高频对数段无缝衔接

    /** 真实 FFT → 混合频段能量。byte 对为实部/虚部，取幅值后归一化 */
    private void analyze(byte[] fft, int samplingRate) {
        int n = fft.length;
        if (n < 16) return;
        int maxBin = n / 2 - 1;
        // 回调给出的采样率单位是毫赫（48000000 = 48kHz），不换算会让所有频段挤到同一个 bin
        double sr = samplingRate;
        if (sr > 100000.0) sr /= 1000.0;
        if (sr <= 0) sr = 44100.0;
        double binHz = sr / (double) n;
        for (int b = 0; b < BANDS; b++) {
            double v;
            if (b < LOW_LINEAR_BANDS && binHz > 0) {
                // ---- 低频：每柱一个独立 bin（中心 = b+1），3-bin 滑动平均保持柱形平滑 ----
                // bin 间隔 46.9Hz，柱间不重叠 bin 区间重心 → 相邻柱出现真实高度差，消除齐头
                int center = b + 1;
                int lo = Math.max(1, center - 1);
                int hi = Math.min(maxBin, center + 1);
                double sum = 0.0;
                int cnt = 0;
                for (int k = lo; k <= hi; k++) {
                    int re = Math.abs((int) fft[2 * k]);
                    int im = Math.abs((int) fft[2 * k + 1]);
                    sum += Math.sqrt(re * re + im * im);
                    cnt++;
                }
                // 均值先算再软限幅（与高频路径一致，避免窗口内峰值被单点主导）
                v = softLimit(sum / Math.max(1, cnt) / 180.0);
                // 低频增益补偿：混合分组均值较原对数分组低，补一档让柱高不缩水
                v *= 1.25;
            } else {
                // ---- 高频：对数分组（保持不变），低频段已被线性路径接管 ----
                int hb = b - LOW_LINEAR_BANDS;
                int rest = BANDS - LOW_LINEAR_BANDS;
                double lo = LOW_LINEAR_END_HZ * Math.pow(MAX_HZ / LOW_LINEAR_END_HZ, hb / (double) rest);
                double hi = LOW_LINEAR_END_HZ * Math.pow(MAX_HZ / LOW_LINEAR_END_HZ, (hb + 1) / (double) rest);
                int from = Math.max(1, (int) Math.floor(lo / binHz));
                int to = Math.min(maxBin, (int) Math.ceil(hi / binHz));
                double sum = 0.0, max = 0.0;
                int cnt = 0;
                for (int k = from; k <= to; k++) {
                    int re = Math.abs((int) fft[2 * k]);
                    int im = Math.abs((int) fft[2 * k + 1]);
                    double m = softLimit(Math.sqrt(re * re + im * im) / 180.0);
                    sum += m;
                    if (m > max) max = m;
                    cnt++;
                }
                if (cnt == 0) {
                    int k = Math.max(1, Math.min(maxBin, from));
                    int re = Math.abs((int) fft[2 * k]);
                    int im = Math.abs((int) fft[2 * k + 1]);
                    max = softLimit(Math.sqrt(re * re + im * im) / 180.0);
                    sum = max;
                    cnt = 1;
                }
                v = 0.6 * (sum / cnt) + 0.4 * max;
                // 高频段(b>=18)能量天然偏低，递增加权 1.4~2.0 让右侧 1/3 也能响应
                if (b >= 18) v *= 1.4 + 0.6 * (b - 18) / (double) (BANDS - 19);
            }
            double target = Math.min(1.0, Math.pow(Math.max(0.0, v), 0.8));
            levels[b] += (float) (target - levels[b]) * (target > levels[b] ? 0.55f : 0.16f);
        }
    }
}
