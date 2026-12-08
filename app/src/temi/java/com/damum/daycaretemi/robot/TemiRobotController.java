package com.damum.daycaretemi.robot;

import android.util.Log;

import com.robotemi.sdk.NlpResult;
import com.robotemi.sdk.Robot;
import com.robotemi.sdk.TtsRequest;
import com.robotemi.sdk.listeners.OnBeWithMeStatusChangedListener;
import com.robotemi.sdk.listeners.OnConversationStatusChangedListener;
import com.robotemi.sdk.listeners.OnDetectionDataChangedListener;
import com.robotemi.sdk.listeners.OnDetectionStateChangedListener;
import com.robotemi.sdk.listeners.OnGoToLocationStatusChangedListener;
import com.robotemi.sdk.listeners.OnLocationsUpdatedListener;
import com.robotemi.sdk.listeners.OnMovementStatusChangedListener;
import com.robotemi.sdk.listeners.OnRobotReadyListener;
import com.robotemi.sdk.permission.OnRequestPermissionResultListener;
import com.robotemi.sdk.permission.Permission;
import com.robotemi.sdk.navigation.model.SpeedLevel;
import com.robotemi.sdk.navigation.model.SafetyLevel;

import com.robotemi.sdk.model.DetectionData;

import android.os.SystemClock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** temi SDK 0.10.80. 동작 확인이 필요한 권한·실기기 상태를 UI에 별도로 알림. */
public final class TemiRobotController extends BaseRobotController implements
        OnRobotReadyListener, OnGoToLocationStatusChangedListener,
        OnMovementStatusChangedListener, OnLocationsUpdatedListener,
        OnDetectionStateChangedListener, OnRequestPermissionResultListener,
        OnBeWithMeStatusChangedListener, OnDetectionDataChangedListener,
        Robot.TtsListener, Robot.AsrListener, OnConversationStatusChangedListener,
        Robot.WakeupWordListener, Robot.NlpListener, Robot.ConversationViewAttachesListener {

    private static final String TAG = "TemiRobot";
    private static final float DETECTION_METERS = 1.5f;
    private static final int REQUEST_DETECTION = 9401;
    private final Robot robot = Robot.getInstance();
    private volatile boolean detectionConfigured;
    private SpeedLevel savedSpeed;     // setCautiousNavigation(true) 전 설정 (메인 스레드에서만 접근)
    private SafetyLevel savedSafety;

    // approachPerson: 따라가기 모드(beWithMe)로 다가가다가, 감지 거리 ARRIVE_METERS 이하가 ARRIVE_HOLD_MS 유지되면 정지
    private static final double ARRIVE_METERS = 0.9;
    private static final long ARRIVE_HOLD_MS = 1000;
    private boolean approaching;   // 메인 스레드에서만 접근
    private long closeSince;
    private volatile String detectionDetail = "temi 연결 후 감지 권한을 설정해 주세요.";

    @Override public void start() {
        robot.addOnRobotReadyListener(this);
        robot.addOnGoToLocationStatusChangedListener(this);
        robot.addOnMovementStatusChangedListener(this);
        robot.addOnLocationsUpdatedListener(this);
        robot.addOnDetectionStateChangedListener(this);
        robot.addOnRequestPermissionResultListener(this);
        robot.addTtsListener(this);
        robot.addOnBeWithMeStatusChangedListener(this);
        robot.addOnDetectionDataChangedListener(this);
        robot.addAsrListener(this);
        robot.addOnConversationStatusChangedListener(this);
        robot.addWakeupWordListener(this);
        // 아래 둘은 진단용: temi 기본 대화(NLU·대화 화면)가 끼어드는지 로그로 확인 (OVERRIDE_NLU 판단)
        robot.addNlpListener(this);
        robot.addConversationViewAttachesListener(this);
        if (robot.isReady()) onRobotReady(true);
    }

    @Override public boolean isDetectionConfigured() { return detectionConfigured; }
    @Override public String detectionStatus() { return detectionDetail; }

    @Override public void requestDetectionPermission() {
        if (!robot.isReady()) {
            updateDetection(false, "temi 연결을 먼저 확인해 주세요.");
            return;
        }
        try {
            if (robot.checkSelfPermission(Permission.SETTINGS) == Permission.GRANTED) {
                enableDetection();
            } else {
                updateDetection(false, "temi 화면에 나타나는 SETTINGS 권한 요청을 허용해 주세요.");
                robot.requestPermissions(Collections.singletonList(Permission.SETTINGS), REQUEST_DETECTION);
            }
        } catch (RuntimeException e) {
            Log.e(TAG, "감지 권한 요청 실패", e);
            updateDetection(false, "권한 요청에 실패했습니다. temi 설정의 앱 권한을 확인해 주세요.");
        }
    }

    private void enableDetection() {
        try {
            if (robot.checkSelfPermission(Permission.SETTINGS) != Permission.GRANTED) {
                updateDetection(false, "SETTINGS 권한이 아직 없습니다.");
                return;
            }
            // SDK에서는 이동하지 않을 때 Detection Mode가 활성화될 수 있음.
            robot.setDetectionModeOn(true, DETECTION_METERS);
            logDetectionDiagnostics();
            updateDetection(true, "감지 모드 요청 완료(1.5m). 실제 사람 감지 시험이 필요합니다.");
        } catch (RuntimeException e) {
            Log.e(TAG, "감지 모드 설정 실패", e);
            updateDetection(false, "감지 모드 설정 실패. Kiosk 앱 선택·로봇 Tracking User 설정을 확인해 주세요.");
        }
    }

    private void updateDetection(boolean configured, String detail) {
        detectionConfigured = configured;
        detectionDetail = detail;
        notifyDetectionConfiguration(configured, detail);
    }

    @Override public void onRequestPermissionResult(Permission permission, int grantResult, int requestCode) {
        if (permission != Permission.SETTINGS || requestCode != REQUEST_DETECTION) return;
        if (grantResult == Permission.GRANTED) enableDetection();
        else updateDetection(false, "감지 기능에 필요한 SETTINGS 권한이 거부되었습니다.");
    }

    @Override public void onRobotReady(boolean ready) {
        Log.i(TAG, "onRobotReady: " + ready);
        notifyReady(ready);
        if (!ready) updateDetection(false, "temi 연결이 끊어졌습니다.");
        else {
            try {
                if (robot.checkSelfPermission(Permission.SETTINGS) == Permission.GRANTED) enableDetection();
                else updateDetection(false, "감지 권한 설정 버튼을 눌러 SETTINGS 권한을 허용하세요.");
            } catch (RuntimeException e) {
                updateDetection(false, "감지 기능 점검 필요. 권한 설정 버튼을 눌러 주세요.");
            }
        }
    }

    @Override public void speak(String text) { robot.speak(TtsRequest.create(text, false)); }
    @Override public void cancelSpeech() { robot.cancelAllTtsRequests(); }
    @Override public void goTo(String location) { robot.goTo(location); }
    @Override public void setCautiousNavigation(boolean on) {
        if (on) {
            // 권한이 없으면 감속이 적용되지 않으므로 예외 → 호출한 쪽은 이동하지 않는다.
            if (robot.checkSelfPermission(Permission.SETTINGS) != Permission.GRANTED) {
                throw new IllegalStateException("조심 주행 설정에 SETTINGS 권한이 필요합니다.");
            }
            if (savedSpeed == null) {   // 켜기 전 설정을 기억 (연속 호출 시 덮어쓰지 않음)
                savedSpeed = robot.getGoToSpeed();
                savedSafety = robot.getNavigationSafety();
            }
            robot.setGoToSpeed(SpeedLevel.SLOW);
            robot.setNavigationSafety(SafetyLevel.HIGH);
        } else {
            if (savedSpeed == null) return;   // 켠 적 없음
            if (robot.checkSelfPermission(Permission.SETTINGS) != Permission.GRANTED) return;
            robot.setGoToSpeed(savedSpeed);
            robot.setNavigationSafety(savedSafety != null ? savedSafety : SafetyLevel.DEFAULT);
            savedSpeed = null;
            savedSafety = null;
        }
        Log.i(TAG, "setCautiousNavigation: " + on);
    }
    @Override public void turnBy(int degrees) { robot.turnBy(degrees); }
    @Override public void tiltHead(int degrees) { robot.tiltAngle(clampTilt(degrees), 0.5f); }
    @Override public void stopMovement() {
        approaching = false;   // 일부러 멈춘 것 → abort가 와도 LOST로 알리지 않음
        robot.stopMovement();
    }

    // ------------------------------------------------------------ 사람에게 다가가기 (temi 실기기 미확인)

    @Override public void approachPerson() {
        approaching = true;
        closeSince = 0;
        notifyApproach(ApproachStatus.SEARCHING);
        robot.beWithMe();
    }

    @Override public void stopApproach() {
        if (!approaching) return;
        approaching = false;
        robot.stopMovement();
    }

    @Override public void onBeWithMeStatusChanged(String status) {
        main.post(() -> {
            Log.i(TAG, "onBeWithMeStatusChanged: " + status);
            if (!approaching || status == null) return;
            switch (status) {
                case OnBeWithMeStatusChangedListener.SEARCH:
                    notifyApproach(ApproachStatus.SEARCHING);
                    break;
                case OnBeWithMeStatusChangedListener.START:
                case OnBeWithMeStatusChangedListener.CALCULATING:
                case OnBeWithMeStatusChangedListener.TRACK:
                    notifyApproach(ApproachStatus.APPROACHING);
                    break;
                case OnBeWithMeStatusChangedListener.OBSTACLE_DETECTED:
                    notifyApproach(ApproachStatus.OBSTACLE);
                    break;
                case OnBeWithMeStatusChangedListener.ABORT:
                    approaching = false;
                    notifyApproach(ApproachStatus.LOST);
                    break;
                default:
                    break;
            }
        });
    }

    /** 감지 모드가 켜져 있어야 온다(SETTINGS 권한 → enableDetection). 안 오면 도착 판정 없이 계속 따라감 */
    @Override public void onDetectionDataChanged(DetectionData data) {
        if (data == null) return;
        final boolean detected = data.isDetected();
        final double distance = data.getDistance();
        main.post(() -> {
            if (!approaching) return;
            if (detected && distance > 0 && distance <= ARRIVE_METERS) {
                long now = SystemClock.elapsedRealtime();
                if (closeSince == 0) {
                    closeSince = now;
                } else if (now - closeSince >= ARRIVE_HOLD_MS) {
                    Log.i(TAG, "approach 도착: " + String.format(java.util.Locale.ROOT, "%.2fm", distance));
                    approaching = false;
                    robot.stopMovement();
                    notifyApproach(ApproachStatus.ARRIVED);
                }
            } else {
                closeSince = 0;
            }
        });
    }
    // ------------------------------------------------------------ 음성 인식 (인식 원문은 로그 금지)

    @Override public void askQuestion(String prompt) {
        Log.i(TAG, "askQuestion: 안내 글자 수 " + (prompt == null ? 0 : prompt.length())
                + " wakeupDisabled=" + robot.isWakeupDisabled());
        robot.askQuestion(prompt == null ? "" : prompt);
    }

    @Override public void finishConversation() {
        Log.i(TAG, "finishConversation");
        robot.finishConversation();
    }

    @Override public void onAsrResult(String asrResult) {
        String text = asrResult == null ? "" : asrResult;
        Log.i(TAG, "onAsrResult: 글자 수 " + text.length());
        notifyAsr(text);
    }

    @Override public void onConversationStatusChanged(int status, String text) {
        ConversationStatus s;
        switch (status) {
            case OnConversationStatusChangedListener.LISTENING: s = ConversationStatus.LISTENING; break;
            case OnConversationStatusChangedListener.THINKING: s = ConversationStatus.THINKING; break;
            case OnConversationStatusChangedListener.SPEAKING: s = ConversationStatus.SPEAKING; break;
            default: s = ConversationStatus.IDLE;
        }
        Log.i(TAG, "onConversationStatusChanged: " + s);   // text(발화·답변)는 남기지 않음
        notifyConversation(s);
    }

    @Override public void onWakeupWord(String wakeupWord, int direction) {
        Log.i(TAG, "onWakeupWord: direction=" + direction);   // 호출어 문장도 남기지 않음
        notifyWakeup();
    }

    /** temi 기본 NLU가 인식 결과를 처리함 = 기본 대화가 끼어든 신호. action 이름만 남긴다(resolvedQuery는 발화라 금지) */
    @Override public void onNlpCompleted(NlpResult result) {
        Log.i(TAG, "diag: onNlpCompleted action=" + (result == null ? null : result.action));
    }

    /** temi 기본 대화 화면이 붙음/떨어짐 = 기본 대화가 끼어든 신호 */
    @Override public void onConversationAttaches(boolean attached) {
        Log.i(TAG, "diag: onConversationAttaches " + attached);
        notifyConversationView(attached);
    }

    @Override public List<String> getLocations() {
        List<String> list = robot.getLocations();
        return list == null ? Collections.emptyList() : new ArrayList<>(list);
    }

    @Override public void onGoToLocationStatusChanged(String location, String status, int id, String description) {
        MoveStatus state = mapGoTo(status);
        if (state != null) notifyGoTo(location, state, description == null ? "" : description);
    }
    @Override public void onMovementStatusChanged(String type, String status) {
        if (!OnMovementStatusChangedListener.TYPE_TURN_BY.equals(type)) return;
        MoveStatus state = mapMovement(status);
        if (state != null) notifyTurn(state);
    }
    @Override public void onLocationsUpdated(List<String> locations) {
        notifyLocations(locations == null ? Collections.emptyList() : new ArrayList<>(locations));
    }
    /** 감지 이벤트가 안 올 때 원인 확인용 (프라이버시 모드면 카메라 꺼짐, 구형 런처는 Kiosk 선택 필요). */
    private void logDetectionDiagnostics() {
        try {
            Log.i(TAG, "diag: detectionModeOn=" + robot.isDetectionModeOn()
                    + " privacyMode=" + robot.getPrivacyMode()
                    + " selectedKiosk=" + robot.isSelectedKioskApp()
                    + " kioskModeOn=" + robot.isKioskModeOn()
                    + " locations=" + robot.getLocations());
        } catch (RuntimeException e) {
            Log.w(TAG, "diag 실패", e);
        }
    }

    @Override public void onDetectionStateChanged(int state) {
        Log.i(TAG, "onDetectionStateChanged: " + state);
        if (state == OnDetectionStateChangedListener.DETECTED) notifyPerson(true);
        else if (state == OnDetectionStateChangedListener.LOST || state == OnDetectionStateChangedListener.IDLE) notifyPerson(false);
    }
    @Override public void onTtsStatusChanged(TtsRequest req) {
        SpeechStatus state;
        switch (req.getStatus()) {
            case STARTED: state = SpeechStatus.STARTED; break;
            case COMPLETED: state = SpeechStatus.COMPLETED; break;
            case CANCELED: state = SpeechStatus.CANCELED; break;
            case ERROR:
            case NOT_ALLOWED: state = SpeechStatus.ERROR; break;
            default: return;
        }
        notifySpeech(req.getSpeech(), state);
    }

    private static MoveStatus mapGoTo(String status) {
        if (status == null) return null;
        switch (status) {
            case OnGoToLocationStatusChangedListener.START: return MoveStatus.START;
            case OnGoToLocationStatusChangedListener.CALCULATING: return MoveStatus.CALCULATING;
            case OnGoToLocationStatusChangedListener.GOING: return MoveStatus.GOING;
            case OnGoToLocationStatusChangedListener.REPOSING: return MoveStatus.REPOSING;
            case OnGoToLocationStatusChangedListener.COMPLETE: return MoveStatus.COMPLETE;
            case OnGoToLocationStatusChangedListener.ABORT: return MoveStatus.ABORT;
            default: return null;
        }
    }
    private static MoveStatus mapMovement(String status) {
        if (status == null) return null;
        switch (status) {
            case OnMovementStatusChangedListener.STATUS_START: return MoveStatus.START;
            case OnMovementStatusChangedListener.STATUS_CALCULATING: return MoveStatus.CALCULATING;
            case OnMovementStatusChangedListener.STATUS_GOING: return MoveStatus.GOING;
            case OnMovementStatusChangedListener.STATUS_OBSTACLE_DETECTED: return MoveStatus.OBSTACLE;
            case OnMovementStatusChangedListener.STATUS_COMPLETE: return MoveStatus.COMPLETE;
            case OnMovementStatusChangedListener.STATUS_ABORT:
            case OnMovementStatusChangedListener.STATUS_NODE_INACTIVE: return MoveStatus.ABORT;
            default: return null;
        }
    }
}
