package com.damum.daycaretemi.safety;

import android.util.Log;

import com.damum.daycaretemi.robot.RobotController;

/**
 * 응급 감지 이벤트를 앱 전체에서 항상 받는 곳. {@code DaycareApp}이 앱 시작 시 하나 만들어 start한다.
 * 어느 화면에 있든(게임 중이어도) {@link SafetyEventBus}에 올라온 이벤트가 여기로 온다.
 *
 * <p>설계 원칙: 응급 대응은 LLM을 거치지 않고 여기서 규칙으로 바로 실행한다.
 * <p>지금은 이벤트를 받는 자리만 있다. 감지 방식(울음·비상 버튼·넘어짐)과 대응
 * (이동 → 자세 확인 → 알림음·빨간 화면·교사 알림 → "테미, 괜찮아"로 해제)은 기능 5 담당이 이 클래스에 채운다.
 */
public final class EmergencyMonitor {

    private static final String TAG = "Emergency";

    private final RobotController robot;
    private final SafetyEventBus.Listener listener = this::onSafetyEvent;
    private boolean started;

    public EmergencyMonitor(RobotController robot) {
        this.robot = robot;
    }

    public void start() {
        if (started) return;
        started = true;
        SafetyEventBus.get().subscribe(listener);
    }

    /** 메인 스레드에서 호출된다 */
    private void onSafetyEvent(SafetyEvent event) {
        Log.i(TAG, "SafetyEvent 수신: " + event);
        // TODO(기능 5): 이벤트 종류별 규칙 대응. robot은 RobotController로만 제어한다.
    }
}
