package com.damum.daycaretemi.safety;

import android.annotation.SuppressLint;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.damum.daycaretemi.DaycareApp;
import com.damum.daycaretemi.R;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 울음 대응 화면. {@link EmergencyMonitor}가 어느 화면에 있든 띄운다. 대응 자체는 {@link CryResponseSession}(앱 전체)이 하고
 * 이 화면은 보여 주기 + 선생님 확인(2초 길게 누르기)만 한다. 아이가 실수로 끄지 못하게 뒤로 가기는 막는다.
 * 찾는 중 = 주황, 알람 = 빨강 깜빡임.
 */
public class CryAlertActivity extends AppCompatActivity implements CryResponseSession.Listener {

    private static final long HOLD_MS = 2_000;
    private static final long FLASH_MS = 600;
    private static final long CLOSE_AFTER_RESOLVE_MS = 1_500;

    private final Handler main = new Handler(Looper.getMainLooper());
    private CryResponseSession session;
    private View root;
    private TextView message, detail, meta, resolve;
    private boolean flashOn;
    private boolean alarm;
    private boolean seenActive;
    private long holdStart;

    private final Runnable flash = new Runnable() {
        @Override public void run() {
            if (!alarm) return;
            flashOn = !flashOn;
            root.setBackgroundColor(color(flashOn ? R.color.cry_alarm_bg : R.color.cry_alarm_bg_dim));
            main.postDelayed(this, FLASH_MS);
        }
    };

    private final Runnable holdTick = new Runnable() {
        @Override public void run() {
            long left = HOLD_MS - (System.currentTimeMillis() - holdStart);
            if (left <= 0) {
                resolve.setText(R.string.cry_resolved);
                session.resolve(System.currentTimeMillis());
                return;
            }
            resolve.setText(getString(R.string.cry_resolve_holding, (int) Math.ceil(left / 1000.0)));
            main.postDelayed(this, 200);
        }
    };

    @SuppressLint("ClickableViewAccessibility")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        setContentView(R.layout.activity_cry_alert);
        root = findViewById(R.id.cry_root);
        message = findViewById(R.id.cry_message);
        detail = findViewById(R.id.cry_detail);
        meta = findViewById(R.id.cry_meta);
        resolve = findViewById(R.id.cry_resolve);
        session = DaycareApp.emergency(this).cryResponse();

        resolve.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    holdStart = System.currentTimeMillis();
                    main.removeCallbacks(holdTick);
                    main.post(holdTick);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    main.removeCallbacks(holdTick);
                    if (session.phase() != CryResponseSession.Phase.IDLE) resolve.setText(R.string.cry_resolve_hint);
                    return true;
                default:
                    return true;
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        session.addListener(this);   // 등록 즉시 현재 상태가 한 번 온다
    }

    @Override
    protected void onStop() {
        session.removeListener(this);
        main.removeCallbacksAndMessages(null);
        alarm = false;
        super.onStop();
    }

    @Override
    public void onCryResponse(CryResponseSession.Snapshot s) {
        if (!s.active()) {
            alarm = false;
            main.removeCallbacks(flash);
            if (seenActive) {
                message.setText(s.message);
                resolve.setText(R.string.cry_resolved);
                root.setBackgroundColor(color(R.color.status_ok));
                main.postDelayed(this::finish, CLOSE_AFTER_RESOLVE_MS);
            } else {
                finish();   // 대응 중이 아닐 때 열린 경우
            }
            return;
        }
        seenActive = true;
        message.setText(s.message);
        detail.setText(s.detail);
        meta.setText(metaLine(s));
        boolean nowAlarm = s.phase == CryResponseSession.Phase.ALARM;
        if (nowAlarm && !alarm) {
            alarm = true;
            main.post(flash);
        } else if (!nowAlarm) {
            alarm = false;
            main.removeCallbacks(flash);
            root.setBackgroundColor(color(R.color.cry_searching_bg));
        }
    }

    /** 아이가 끄지 못하게 뒤로 가기를 막는다 (선생님은 확인 버튼) */
    @SuppressLint("MissingSuperCall")
    @Override
    public void onBackPressed() { }

    private String metaLine(CryResponseSession.Snapshot s) {
        StringBuilder sb = new StringBuilder();
        sb.append("감지 ").append(new SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(new Date(s.detectedAtMs)));
        if (s.directionDeg != null) sb.append(" · 소리 방향 ").append(directionText(s.directionDeg));
        if (s.childConfirmed) sb.append(" · 카메라 확인");
        return sb.toString();
    }

    static String directionText(float deg) {
        int d = Math.round(deg);
        if (Math.abs(d) < 20) return "앞";
        if (Math.abs(d) > 160) return "뒤";
        return (d > 0 ? "왼쪽 " : "오른쪽 ") + Math.abs(d) + "°";
    }

    private int color(int id) {
        return ContextCompat.getColor(this, id);
    }
}
