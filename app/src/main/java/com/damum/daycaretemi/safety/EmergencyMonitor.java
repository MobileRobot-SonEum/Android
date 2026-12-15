package com.damum.daycaretemi.safety;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.damum.daycaretemi.robot.RobotController;
import com.damum.daycaretemi.server.EventReporter;
import com.damum.daycaretemi.vision.LandmarkStream;

/**
 * 응급 감지 이벤트를 앱 전체에서 항상 받는 곳. {@code DaycareApp}이 앱 시작 시 하나 만들어 start한다.
 * 어느 화면에 있든(게임 중이어도) {@link SafetyEventBus}에 올라온 이벤트가 여기로 온다.
 *
 * <p>설계 원칙: 응급 대응은 LLM을 거치지 않고 여기서 규칙으로 바로 실행한다.
 * <ul>
 *   <li><b>울음(CRY_DETECTED)</b>: {@link CryResponseSession} — 방향 회전 → 카메라(노트북 MediaPipe)로 우는 아이 확인 →
 *       다가가기 → 안부 → 알람·빨간 화면({@link CryAlertActivity}) → 선생님 확인. 울음·방향은 팀원 노트북 서버에서
 *       {@link CryAudioLink}로 받는다.</li>
 *   <li>비상 버튼·넘어짐·해제 음성: 아직 대응 없음 (기능 5 나머지).</li>
 * </ul>
 */
public final class EmergencyMonitor {

    private static final String TAG = "Emergency";

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CryResponseSession cry;
    private final CryAudioLink audioLink = new CryAudioLink();
    private final LandmarkStream vision;
    private final EventReporter reporter;
    private final SafetyEventBus.Listener listener = this::onSafetyEvent;
    private boolean started;

    public EmergencyMonitor(Context context, RobotController robot) {
        this.app = context.getApplicationContext();
        this.vision = new LandmarkStream(app);
        this.reporter = new EventReporter(app);
        this.cry = new CryResponseSession(robot, vision, new AlarmSound(), reporter);
    }

    public void start() {
        if (started) return;
        started = true;
        cry.attach();
        SafetyEventBus.get().subscribe(listener);
        audioLink.start();
        Log.i(TAG, "울음 감지 서버: " + audioLink.state()
                + " / 카메라 확인: " + (vision.problem() == null ? "사용" : vision.problem())
                + " / 사건 기록: " + (reporter.problem() == null ? "사용" : reporter.problem()));
    }

    public CryResponseSession cryResponse() {
        return cry;
    }

    /** 연결 테스트 화면 등 표시용 */
    public String describe() {
        return "울음 감지 서버: " + audioLink.state()
                + "\n카메라 확인(노트북): " + (vision.problem() == null ? "설정됨" : vision.problem())
                + "\n사건 기록(/events): " + (reporter.problem() == null ? "설정됨" : reporter.problem());
    }

    /** 메인 스레드에서 호출된다 */
    private void onSafetyEvent(SafetyEvent event) {
        Log.i(TAG, "SafetyEvent 수신: " + event);
        if (event.type == SafetyEvent.Type.CRY_DETECTED) {
            // 같은 이벤트를 받은 다른 기능(배식·숨바꼭질 등)이 먼저 멈추도록 한 박자 뒤에 시작
            main.post(() -> {
                if (cry.onCry(event, System.currentTimeMillis())) showAlertScreen();
            });
        }
        // TODO(기능 5): 비상 버튼·넘어짐·해제 음성 대응. robot은 RobotController로만 제어한다.
    }

    private void showAlertScreen() {
        Intent i = new Intent(app, CryAlertActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP
                        | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        app.startActivity(i);
    }
}
