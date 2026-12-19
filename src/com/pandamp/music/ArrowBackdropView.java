package com.pandamp.music;

import android.content.Context;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/**
 * 下箭头下方的模糊弧形半透明背景。
 * 原版表现为灰白色椭圆顶部从屏幕底边露出，边缘带轻微模糊。
 */
public class ArrowBackdropView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    public ArrowBackdropView(Context c) { super(c); init(c); }
    public ArrowBackdropView(Context c, AttributeSet a) { super(c, a); init(c); }

    private void init(Context c) {
        // BlurMaskFilter 在硬件加速下无效，此 View 很小且静态，用软件层即可
        setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        paint.setColor(0x1AFFFFFF); // 约 10% 白，叠在深灰底上接近原版 #333
        float blur = 6f * c.getResources().getDisplayMetrics().density;
        paint.setMaskFilter(new BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float cx = w / 2f;
        float ovalW = w * 0.82f;
        float ry = h * 0.31f;
        // 椭圆中心落在 view 底边(屏幕底)，只露出上半弧
        RectF r = new RectF(cx - ovalW / 2f, h - ry, cx + ovalW / 2f, h + ry);
        canvas.drawOval(r, paint);
    }
}
