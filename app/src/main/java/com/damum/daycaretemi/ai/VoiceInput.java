package com.damum.daycaretemi.ai;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.damum.daycaretemi.robot.RobotController;

/**
 * AI 모드 음성 입력 (선생님 AI·친구 테미 공통). {@link RobotController#askQuestion}으로 temi가 안내를 말하고 듣는다.
 * <ul>
 *   <li>상태는 이 클래스가 직접 관리한다: temi의 대화 상태 콜백은 OVERRIDE_CONVERSATION_LAYER Kiosk 앱에만 오기 때문</li>
 *   <li>듣기 시작 뒤 {@link #TIMEOUT_MS} 안에 결과가 없거나 빈 결과면 실패(무음)</li>
 *   <li>"헤이 테미" 호출어로 듣기 시작한 경우({@code onWakeup})도 화면이 켜져 있으면 결과를 받는다</li>
 * </ul>
 * Activity의 onStart에서 {@link #attach}, onStop에서 {@link #detach}. 콜백은 메인 스레드.
 * <p><b>개인정보:</b> 인식 문장(아이 발화일 수 있음)은 로그에 남기지 않는다. 글자 수만.
 */
public final class VoiceInput {

    private static final String TAG = "VoiceInput";
    /** 안내 말하기 + 듣기 + 인식까지 기다리는 시간 */
    static final long TIMEOUT_MS = 15_000;
    /** temi 대화 막대가 닫힌 뒤 결과를 더 기다리는 시간 */
    static final long END_GRACE_MS = 1_500;

    public enum State { IDLE, LISTENING, RECOGNIZING }

    public interface Callback {
        void onVoiceState(State state);

        /** 인식된 문장 (비어 있지 않음) */
        void onVoiceResult(String text);

        /** 무음·시간 초과·temi 연결 안 됨. reason은 화면 표시용 */
        void onVoiceFailed(String reason);
    }

    private final RobotController robot;
    private final Callback callback;
    private final Handler main = new Handler(Looper.getMainLooper());
    private State state = State.IDLE;
    private boolean attached;
    private long cancelledAt;   // 취소 직후 늦게 온 결과는 버린다

    private final Runnable timeout = new Runnable() {
        @Override
        public void run() {
            if (state == State.IDLE) return;
            Log.i(TAG, "시간 초과 (결과 없음)");
            robot.finishConversation();
            setState(State.IDLE);
            callback.onVoiceFailed("잘 듣지 못했어요");
        }
    };

    private final Runnable endedWithoutResult = new Runnable() {
        @Override
        public void run() {
            if (state == State.IDLE) return;
            Log.i(TAG, "temi가 결과 없이 듣기를 끝냄 (무음)");
            main.removeCallbacks(timeout);
            setState(State.IDLE);
            callback.onVoiceFailed("잘 듣지 못했어요");
        }
    };

    private final RobotController.Listener listener = new RobotController.Listener() {
        @Override
        public void onAsrResult(String text) {
            String t = text == null ? "" : text.trim();
            Log.i(TAG, "인식 결과: 글자 수 " + t.length() + " (state=" + state + ")");
            if (state == State.IDLE && SystemClock.elapsedRealtime() - cancelledAt < 3_000) return;
            main.removeCallbacks(timeout);
            main.removeCallbacks(endedWithoutResult);
            setState(State.IDLE);
            if (t.isEmpty()) callback.onVoiceFailed("잘 듣지 못했어요");
            else callback.onVoiceResult(t);
        }

        @Override
        public void onWakeup() {
            // 호출어로 temi가 듣기 시작: 이 화면에서 받는다
            if (state != State.IDLE) return;
            setState(State.LISTENING);
            main.removeCallbacks(timeout);
            main.postDelayed(timeout, TIMEOUT_MS);
        }

        @Override
        public void onConversationViewChanged(boolean shown) {
            // temi가 결과 없이 듣기를 끝냄(무음) → 늦게 오는 결과를 잠깐 기다린 뒤 실패 처리 (15초까지 기다리지 않게)
            main.removeCallbacks(endedWithoutResult);
            if (!shown && state != State.IDLE) main.postDelayed(endedWithoutResult, END_GRACE_MS);
        }

        @Override
        public void onConversationStatus(RobotController.ConversationStatus s) {
            // 오면 쓰고, 안 와도 동작한다
            if (state == State.IDLE) return;
            if (s == RobotController.ConversationStatus.THINKING) setState(State.RECOGNIZING);
            else if (s == RobotController.ConversationStatus.LISTENING) setState(State.LISTENING);
        }
    };

    public VoiceInput(RobotController robot, Callback callback) {
        this.robot = robot;
        this.callback = callback;
    }

    public void attach() {
        if (attached) return;
        attached = true;
        robot.addListener(listener);
    }

    /** 화면을 떠날 때: 듣는 중이면 멈춘다 */
    public void detach() {
        if (!attached) return;
        attached = false;
        robot.removeListener(listener);
        cancel();
    }

    /** temi가 prompt를 말한 뒤 듣는다 */
    public void listen(String prompt) {
        if (!robot.isReady()) {
            callback.onVoiceFailed("temi가 연결되지 않았어요");
            return;
        }
        main.removeCallbacks(timeout);
        main.removeCallbacks(endedWithoutResult);
        setState(State.LISTENING);
        robot.askQuestion(prompt == null ? "" : prompt);
        main.postDelayed(timeout, TIMEOUT_MS);
    }

    /** 듣기 취소 (결과 콜백 없음) */
    public void cancel() {
        main.removeCallbacks(timeout);
        main.removeCallbacks(endedWithoutResult);
        if (state != State.IDLE) {
            cancelledAt = SystemClock.elapsedRealtime();
            robot.finishConversation();
            setState(State.IDLE);
        }
    }

    public State state() {
        return state;
    }

    private void setState(State s) {
        if (state == s) return;
        state = s;
        callback.onVoiceState(s);
    }
}
