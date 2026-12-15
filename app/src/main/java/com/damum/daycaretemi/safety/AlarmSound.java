package com.damum.daycaretemi.safety;

import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * 현장 알람음: 경보음을 짧게 끊어 반복한다(사이사이 temi가 "선생님!"을 말할 틈).
 * 시스템 음량은 바꾸지 않는다 — temi 음량이 너무 낮으면 temi 설정에서 올린다.
 */
public final class AlarmSound implements CryResponseSession.Alarm {

    private static final String TAG = "AlarmSound";
    private static final int TONE = ToneGenerator.TONE_CDMA_EMERGENCY_RINGBACK;
    private static final int BEEP_MS = 1_200;
    private static final int PERIOD_MS = 2_000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private ToneGenerator tone;
    private boolean on;

    private final Runnable beep = new Runnable() {
        @Override public void run() {
            if (!on) return;
            if (tone != null) tone.startTone(TONE, BEEP_MS);
            main.postDelayed(this, PERIOD_MS);
        }
    };

    @Override public void start() {
        if (on) return;
        on = true;
        try {
            tone = new ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME);
        } catch (RuntimeException e) {
            Log.w(TAG, "알람음 준비 실패: " + e.getClass().getSimpleName());
            tone = null;   // 소리가 안 나도 빨간 화면·temi 음성은 계속
        }
        main.post(beep);
    }

    @Override public void stop() {
        on = false;
        main.removeCallbacks(beep);
        if (tone != null) {
            tone.stopTone();
            tone.release();
            tone = null;
        }
    }
}
