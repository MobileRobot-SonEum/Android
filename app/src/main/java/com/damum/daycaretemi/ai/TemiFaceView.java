package com.damum.daycaretemi.ai;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.View;

import androidx.core.content.ContextCompat;

import com.damum.daycaretemi.R;

/**
 * 친구 테미 화면의 얼굴 (그림으로 그림 — Android 6에서 안 보이는 이모지를 피하려고).
 * IDLE: 웃는 얼굴·가끔 깜박임 / THINKING: 위쪽을 보며 생각 / SPEAKING: 입이 움직임.
 */
public final class TemiFaceView extends View {

    public enum Mood { IDLE, THINKING, SPEAKING }

    private static final long BLINK_EVERY_MS = 3600;
    private static final long BLINK_MS = 140;

    private final Paint face = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint eye = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pupil = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cheek = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mouth = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final long t0 = SystemClock.uptimeMillis();
    private Mood mood = Mood.IDLE;

    public TemiFaceView(Context context, AttributeSet attrs) {
        super(context, attrs);
        face.setColor(ContextCompat.getColor(context, R.color.face_bg));
        eye.setColor(ContextCompat.getColor(context, R.color.face_eye));
        pupil.setColor(ContextCompat.getColor(context, R.color.face_pupil));
        cheek.setColor(ContextCompat.getColor(context, R.color.face_cheek));
        mouth.setColor(ContextCompat.getColor(context, R.color.face_eye));
        mouth.setStrokeCap(Paint.Cap.ROUND);
    }

    public void setMood(Mood m) {
        if (mood == m) return;
        mood = m;
        invalidate();
    }

    public Mood mood() {
        return mood;
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight();
        float s = Math.min(w, h);
        float cx = w / 2f, cy = h / 2f;
        float half = s * 0.48f;
        rect.set(cx - half, cy - half, cx + half, cy + half);
        c.drawRoundRect(rect, s * 0.16f, s * 0.16f, face);

        long t = SystemClock.uptimeMillis() - t0;
        float eyeR = s * 0.11f, pupilR = s * 0.05f;
        float ex = s * 0.18f, ey = cy - s * 0.08f;
        // 눈동자 방향: 생각할 때는 오른쪽 위를 천천히 오간다
        float dx = 0, dy = 0;
        if (mood == Mood.THINKING) {
            double a = t / 600.0;
            dx = (float) (eyeR * 0.35 + Math.sin(a) * eyeR * 0.15);
            dy = -eyeR * 0.45f;
        }
        boolean blink = mood != Mood.THINKING && (t % BLINK_EVERY_MS) < BLINK_MS;
        for (int side = -1; side <= 1; side += 2) {
            float x = cx + side * ex;
            if (blink) {
                rect.set(x - eyeR, ey - eyeR * 0.15f, x + eyeR, ey + eyeR * 0.15f);
                c.drawRoundRect(rect, eyeR, eyeR, eye);
            } else {
                c.drawCircle(x, ey, eyeR, eye);
                c.drawCircle(x + dx, ey + dy, pupilR, pupil);
            }
            c.drawCircle(cx + side * s * 0.30f, cy + s * 0.10f, s * 0.06f, cheek);
        }

        float my = cy + s * 0.18f;
        float mw = s * 0.16f;
        mouth.setStrokeWidth(s * 0.035f);
        switch (mood) {
            case SPEAKING: {
                float open = (float) (0.25 + 0.75 * Math.abs(Math.sin(t / 110.0)));
                mouth.setStyle(Paint.Style.FILL);
                rect.set(cx - mw * 0.7f, my - s * 0.05f * open, cx + mw * 0.7f, my + s * 0.07f * open);
                c.drawOval(rect, mouth);
                break;
            }
            case THINKING:
                mouth.setStyle(Paint.Style.FILL);
                c.drawCircle(cx + mw * 0.3f, my + s * 0.01f, s * 0.03f, mouth);
                break;
            default:
                mouth.setStyle(Paint.Style.STROKE);
                rect.set(cx - mw, my - s * 0.08f, cx + mw, my + s * 0.06f);
                c.drawArc(rect, 20, 140, false, mouth);
        }
        if (isShown()) postInvalidateDelayed(mood == Mood.IDLE ? 60 : 33);
    }
}
