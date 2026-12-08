package com.damum.daycaretemi.ai;

import android.app.Activity;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;

/**
 * temi 런처가 음성 인식 직후 자기 화면을 띄워 앱을 가리는 경우를 되돌린다 (AI 모드 두 화면 공통).
 * <p>
 * 2026-12-08 temi 실기기: "간식 배식 해줘"처럼 말하면 onAsrResult가 앱에 온 뒤 0.6초 만에 런처가
 * TabContainerActivity("…을 찾을 수 없습니다")를 띄움. OVERRIDE_NLU로도 막히지 않음(onNlpCompleted 안 옴).
 * 앱 화면이 onStop되면서 PIN 잠금·자동 전송 취소가 일어나 지시가 서버로 가지 않았다.
 * <p>
 * 사용: 음성 듣기 시작·결과 때 {@link #mark()}, onStop 맨 앞에서 {@link #reclaimIfTakenOver}가 true면
 * 잠금·취소 없이 화면만 앞으로 다시 가져온다. 사용자가 '뒤로'로 나가는 경우(isFinishing)는 해당 없음.
 */
final class VoiceTakeoverGuard {

    private static final String TAG = "VoiceInput";
    /** 음성 결과 뒤 이 시간 안에 화면이 가려지면 temi 런처가 가린 것으로 본다 */
    static final long WINDOW_MS = 4000;

    private long lastVoiceAt = -WINDOW_MS - 1;

    void mark() {
        lastVoiceAt = SystemClock.elapsedRealtime();
    }

    /** 방금 음성 입력이 있었고 사용자가 화면을 닫는 중이 아니면 화면을 다시 앞으로 가져오고 true */
    boolean reclaimIfTakenOver(Activity activity) {
        if (activity.isFinishing() || activity.isChangingConfigurations()) return false;
        if (SystemClock.elapsedRealtime() - lastVoiceAt > WINDOW_MS) return false;
        lastVoiceAt = -WINDOW_MS - 1;   // 한 번만
        Log.i(TAG, "temi 화면이 음성 입력 직후 앱을 가림 → 다시 앞으로");
        activity.startActivity(new Intent(activity, activity.getClass())
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        return true;
    }
}
