package com.damum.daycaretemi.cleanup;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/** 카메라 프리뷰의 중앙 측정 영역을 보여주는 터치 불가능 가이드. */
public final class CleanupFocusView extends View {
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dim = new Paint(Paint.ANTI_ALIAS_FLAG);
    public CleanupFocusView(Context context, AttributeSet attrs) { super(context, attrs); setClickable(false); }
    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        float l = getWidth() * 0.18f, r = getWidth() * 0.82f;
        float t = getHeight() * 0.17f, b = getHeight() * 0.83f;
        // 카메라 회전/비율에 따라 표시 가이드는 근사치. 실제 샘플링도 프레임 중앙을 사용한다.
        dim.setColor(0x44000000);
        c.drawRect(0, 0, getWidth(), t, dim);
        c.drawRect(0, b, getWidth(), getHeight(), dim);
        c.drawRect(0, t, l, b, dim);
        c.drawRect(r, t, getWidth(), b, dim);
        stroke.setColor(Color.WHITE);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(5f);
        c.drawRoundRect(new RectF(l, t, r, b), 10f, 10f, stroke);
        stroke.setStyle(Paint.Style.FILL);
        stroke.setTextSize(23f);
        stroke.setTextAlign(Paint.Align.CENTER);
        c.drawText("정리 구역을 중앙에 맞춰 주세요", getWidth()/2f, t + 30f, stroke);
    }
}
