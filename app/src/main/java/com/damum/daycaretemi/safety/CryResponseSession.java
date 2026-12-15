package com.damum.daycaretemi.safety;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.Nullable;

import com.damum.daycaretemi.robot.RobotController;
import com.damum.daycaretemi.vision.CryingCues;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * 울음 감지 → 현장 대응 (규칙, LLM 없음). 메인 스레드에서만 사용. Android UI 없음 → verification/에서 시험.
 * <pre>
 * 울음(방향) ─→ TURNING(그 방향으로 회전) ─→ LOOKING(카메라 → 노트북 MediaPipe로 우는 모습 확인)
 *    확인 → (가운데가 아니면 CENTERING 작은 회전 → LOOKING) → APPROACHING(temi 사람 감지로 다가가기)
 *    못 찾음 → 옆(+45°, -45°)도 살펴봄 → 그래도 없으면 바로 ALARM
 *    카메라를 못 쓰면 → 바로 APPROACHING (그 방향의 가장 가까운 사람)
 * APPROACHING ─도착·놓침·시간 초과→ COMFORTING("괜찮아?" 말하기) ─→ ALARM(알람음 + 빨간 화면 + 선생님 부르기)
 * 선생님이 화면 버튼으로 확인 → resolve() → IDLE (잠깐 동안 새 울음 무시)
 * </pre>
 * <b>안전:</b> 어느 단계에서 막히든 감지 후 {@link #ALARM_DEADLINE_MS} 안에는 반드시 ALARM으로 간다.
 * temi 연결이 끊겨도 태블릿 알람은 울린다. 아이의 대답은 듣지 않는다(temi 음성 인식은 클라우드라 아이 음성이 밖으로 나감).
 */
public final class CryResponseSession {

    private static final String TAG = "CryResponse";

    // ---- 조정값 (temi 실기기에서 맞출 것)
    /** 이 각도보다 작으면 돌지 않는다 */
    static final int MIN_TURN_DEG = 15;
    static final long TURN_TIMEOUT_MS = 8_000;
    /** 카메라로 살펴볼 때 고개 각도 (아이 키 높이) */
    public static final int LOOK_TILT_DEG = -5;
    /** 한 방향을 살펴보는 시간 */
    static final long LOOK_MS = 8_000;
    /** 회전 직후 흔들린 프레임은 버린다 */
    static final long SETTLE_MS = 800;
    /** 울음 방향에서 못 찾으면 추가로 돌아볼 각도 (차례로, 직전 위치 기준 상대 회전) → 들은 방향 기준 +45°, -45° */
    static final int[] SCAN_TURNS = {45, -90};
    /** temi 머리 카메라 가로 화각(추정값 — 실기기에서 확인) */
    static final float CAMERA_HFOV_DEG = 60f;
    /** 카메라 프레임이 좌우 반전이면 true (노트북 서버는 반전 안 한 원본을 받는다고 가정) */
    static final boolean IMAGE_MIRRORED = false;
    /** 아이가 화면 가운데에서 이만큼(화면 폭 비율) 벗어나 있으면 돌아서 맞춘다 */
    static final float CENTER_TOLERANCE = 0.12f;
    static final int MAX_CENTER_TURNS = 3;
    static final long APPROACH_TIMEOUT_MS = 30_000;
    static final long SPEECH_TIMEOUT_MS = 10_000;
    /** 감지 후 이 시간이 지나면 어느 단계든 알람 */
    static final long ALARM_DEADLINE_MS = 45_000;
    /** 알람 중 선생님 부르는 말 반복 간격 */
    static final long CALL_REPEAT_MS = 20_000;
    /** 해제 후 이 시간 동안 새 울음은 무시 (선생님이 달래는 중에도 울음은 계속 들리므로) */
    static final long COOLDOWN_MS = 30_000;

    public static final String COMFORT_TEXT = "괜찮아? 많이 속상했구나. 선생님을 불러 줄게.";
    public static final String CALL_TEXT = "선생님! 여기 우는 친구가 있어요. 와 주세요.";
    public static final String CALL_TEXT_NOT_FOUND = "선생님! 우는 소리가 들렸어요. 친구를 살펴봐 주세요.";

    public enum Phase { IDLE, TURNING, LOOKING, CENTERING, APPROACHING, COMFORTING, ALARM }

    /** 카메라 → 노트북 MediaPipe. 결과는 메인 스레드에서 sink로 */
    public interface Vision {
        /** 설정·권한 등으로 쓸 수 없으면 false (그러면 카메라 확인 없이 다가간다) */
        boolean available();
        void start(FrameSink sink);
        void stop();
    }

    public interface FrameSink {
        void onFrame(CryingCues.Result result);
        /** 연결 실패·끊김. 이후 프레임은 오지 않는다 */
        void onVisionError(String reason);
    }

    /** 현장 알람(소리). 빨간 화면은 UI가 Snapshot.phase == ALARM을 보고 그린다 */
    public interface Alarm {
        void start();
        void stop();
    }

    /** 에이전트 서버 사건 기록 (POST /events). 실패해도 현장 대응에 영향 없어야 한다 */
    public interface Reporter {
        void detected(String incidentId, SafetyEvent event);
        void alerted(String incidentId, long timeMs, boolean childConfirmed);
        void resolved(String incidentId, long timeMs);
    }

    public interface Listener {
        void onCryResponse(Snapshot s);
    }

    public static final class Snapshot {
        public final Phase phase;
        public final String message;
        /** 카메라 판별 근거 등 (선생님용 보조 설명) */
        public final String detail;
        /** 카메라로 우는 모습을 확인했는지 */
        public final boolean childConfirmed;
        @Nullable public final Float directionDeg;
        @Nullable public final String incidentId;
        public final long detectedAtMs;

        Snapshot(Phase phase, String message, String detail, boolean childConfirmed,
                 @Nullable Float directionDeg, @Nullable String incidentId, long detectedAtMs) {
            this.phase = phase;
            this.message = message;
            this.detail = detail;
            this.childConfirmed = childConfirmed;
            this.directionDeg = directionDeg;
            this.incidentId = incidentId;
            this.detectedAtMs = detectedAtMs;
        }

        public boolean active() {
            return phase != Phase.IDLE;
        }
    }

    private final RobotController robot;
    private final Vision vision;
    private final Alarm alarm;
    private final Reporter reporter;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArraySet<Listener> listeners = new CopyOnWriteArraySet<>();
    private final CryingCues.Tracker tracker = new CryingCues.Tracker();
    private final Random random = new Random();

    private Phase phase = Phase.IDLE;
    private String message = "";
    private String detail = "";
    private boolean childConfirmed;
    private boolean visionOn;
    /** 이번 사건에서 카메라 확인이 실패함 → 다시 켜지 않는다 */
    private boolean visionFailed;
    private int scanIndex;
    private int centerTurns;
    private long ignoreFramesUntil;
    private long cooldownUntil;
    private long detectedAtMs;
    private Float directionDeg;
    private String incidentId;
    private String spokenText;
    private boolean attached;

    private final Runnable stepTimeout = this::onStepTimeout;
    private final Runnable deadline = () -> {
        if (phase != Phase.IDLE && phase != Phase.ALARM) startAlarm("시간 안에 아이에게 가지 못해 바로 선생님을 불러요.");
    };
    private final Runnable repeatCall = new Runnable() {
        @Override public void run() {
            if (phase != Phase.ALARM) return;
            speak(childConfirmed ? CALL_TEXT : CALL_TEXT_NOT_FOUND);
            main.postDelayed(this, CALL_REPEAT_MS);
        }
    };

    private final RobotController.Listener robotListener = new RobotController.Listener() {
        @Override public void onReadyChanged(boolean ready) {
            if (!ready && phase != Phase.IDLE && phase != Phase.ALARM) {
                startAlarm("temi 연결이 끊겨 이 자리에서 선생님을 불러요.");
            }
        }

        @Override public void onTurnStatus(RobotController.MoveStatus status) {
            if (status != RobotController.MoveStatus.COMPLETE && status != RobotController.MoveStatus.ABORT) return;
            if (phase == Phase.TURNING || phase == Phase.CENTERING) startLooking();
        }

        @Override public void onApproachStatus(RobotController.ApproachStatus status) {
            if (phase != Phase.APPROACHING) return;
            if (status == RobotController.ApproachStatus.ARRIVED) {
                comfort();
            } else if (status == RobotController.ApproachStatus.LOST) {
                detail = "다가가다 아이를 놓쳤어요.";
                comfort();
            }
        }

        @Override public void onSpeechStatus(String text, RobotController.SpeechStatus status) {
            if (phase != Phase.COMFORTING || status == RobotController.SpeechStatus.STARTED) return;
            if (spokenText != null && spokenText.equals(text)) startAlarm(null);
        }
    };

    private final FrameSink sink = new FrameSink() {
        @Override public void onFrame(CryingCues.Result r) {
            if (!visionOn || phase != Phase.LOOKING) return;
            if (android.os.SystemClock.elapsedRealtime() < ignoreFramesUntil) return;
            onVisionFrame(r);
        }

        @Override public void onVisionError(String reason) {
            if (!visionOn) return;
            visionOn = false;
            visionFailed = true;
            vision.stop();
            Log.w(TAG, "카메라 확인 불가: " + reason);
            if (phase == Phase.LOOKING || phase == Phase.CENTERING || phase == Phase.TURNING) {
                detail = "카메라 확인 불가 — 가장 가까운 친구에게 가요";
                if (phase == Phase.LOOKING) approach();
            }
        }
    };

    public CryResponseSession(RobotController robot, Vision vision, Alarm alarm, Reporter reporter) {
        this.robot = robot;
        this.vision = vision;
        this.alarm = alarm;
        this.reporter = reporter;
    }

    public void attach() {
        if (attached) return;
        attached = true;
        robot.addListener(robotListener);
    }

    public void addListener(Listener l) {
        listeners.add(l);
        l.onCryResponse(snapshot());
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    public Phase phase() {
        return phase;
    }

    public Snapshot snapshot() {
        return new Snapshot(phase, message, detail, childConfirmed, directionDeg, incidentId, detectedAtMs);
    }

    /**
     * 울음 감지 이벤트. 이미 대응 중이거나 해제 직후({@link #COOLDOWN_MS})면 무시하고 false.
     */
    public boolean onCry(SafetyEvent event, long nowMs) {
        if (event.type != SafetyEvent.Type.CRY_DETECTED) return false;
        if (phase != Phase.IDLE) return false;
        if (nowMs < cooldownUntil) {
            Log.i(TAG, "해제 직후라 울음 무시");
            return false;
        }
        detectedAtMs = event.timestampMs;
        directionDeg = event.directionDeg;
        incidentId = newIncidentId(event.timestampMs);
        childConfirmed = false;
        visionFailed = false;
        scanIndex = 0;
        centerTurns = 0;
        detail = "";
        Log.i(TAG, "울음 대응 시작 " + event);
        reporter.detected(incidentId, event);
        main.postDelayed(deadline, ALARM_DEADLINE_MS);

        robot.stopMovement();
        robot.cancelSpeech();
        if (!robot.isReady()) {
            startAlarm("temi가 연결되지 않아 이 자리에서 선생님을 불러요.");
            return true;
        }
        robot.tiltHead(LOOK_TILT_DEG);
        int turn = directionDeg == null ? 0 : Math.round(directionDeg);
        if (Math.abs(turn) >= MIN_TURN_DEG) {
            turn(Phase.TURNING, turn, "우는 소리가 난 쪽으로 돌고 있어요");
        } else {
            startLooking();
        }
        return true;
    }

    /** 선생님이 화면에서 확인(해제). 어느 단계에서든 모든 동작을 멈춘다 */
    public void resolve(long nowMs) {
        if (phase == Phase.IDLE) return;
        String id = incidentId;
        stopEverything();
        robot.tiltHead(0);
        phase = Phase.IDLE;
        message = "선생님이 확인했어요.";
        cooldownUntil = nowMs + COOLDOWN_MS;
        reporter.resolved(id, System.currentTimeMillis());
        Log.i(TAG, "선생님 확인으로 해제");
        publish();
    }

    // ------------------------------------------------------------------ 단계

    private void turn(Phase p, int degrees, String msg) {
        phase = p;
        message = msg;
        stopVision();
        main.removeCallbacks(stepTimeout);
        main.postDelayed(stepTimeout, TURN_TIMEOUT_MS);
        robot.turnBy(degrees);
        publish();
    }

    private void startLooking() {
        main.removeCallbacks(stepTimeout);
        if (!visionOn && (visionFailed || !vision.available())) {
            if (detail.isEmpty()) detail = "카메라 확인 없이 가장 가까운 친구에게 가요";
            approach();
            return;
        }
        phase = Phase.LOOKING;
        message = childConfirmed ? "우는 친구 쪽으로 맞추고 있어요" : "우는 친구를 찾고 있어요";
        tracker.reset();
        ignoreFramesUntil = android.os.SystemClock.elapsedRealtime() + SETTLE_MS;
        if (!visionOn) {
            visionOn = true;
            vision.start(sink);
        }
        main.postDelayed(stepTimeout, LOOK_MS + SETTLE_MS);
        publish();
    }

    private void onVisionFrame(CryingCues.Result r) {
        tracker.add(r);
        if (r.personVisible && !r.cues.isEmpty()) detail = "보이는 모습: " + r.cues;
        if (!childConfirmed && tracker.confirmed()) {
            childConfirmed = true;
            detail = "우는 모습 확인" + (r.cues.isEmpty() ? "" : " (" + r.cues + ")");
            Log.i(TAG, "우는 모습 확인 " + r);
        }
        if (!childConfirmed) {
            publish();
            return;
        }
        float x = tracker.targetX();
        if (x < 0) return;
        float offset = x - 0.5f;
        if (Math.abs(offset) > CENTER_TOLERANCE && centerTurns < MAX_CENTER_TURNS) {
            centerTurns++;
            turn(Phase.CENTERING, centerTurnDegrees(x), "우는 친구 쪽으로 맞추고 있어요");
            return;
        }
        approach();
    }

    /** 화면 가로 위치 → 돌 각도 (+ 왼쪽). 반전 안 된 원본에서 왼쪽(x<0.5)에 있으면 temi의 왼쪽 */
    static int centerTurnDegrees(float x) {
        float deg = (0.5f - x) * CAMERA_HFOV_DEG;
        if (IMAGE_MIRRORED) deg = -deg;
        return Math.round(deg);
    }

    private void onStepTimeout() {
        switch (phase) {
            case TURNING:
            case CENTERING:
                robot.stopMovement();
                startLooking();
                break;
            case LOOKING:
                if (childConfirmed || tracker.framesWithPerson() * 2 >= Math.max(1, tracker.frames())
                        && tracker.framesWithPerson() > 0) {
                    // 확인했거나, 우는 모습은 아니어도 그 방향에 사람이 계속 보였으면 다가가서 살핀다
                    if (!childConfirmed) detail = "우는 모습은 확인 못 했지만 그 쪽 친구에게 가요";
                    approach();
                } else if (scanIndex < SCAN_TURNS.length) {
                    int t = SCAN_TURNS[scanIndex++];
                    turn(Phase.TURNING, t, "주변을 더 살펴보고 있어요");
                } else {
                    startAlarm("우는 친구를 찾지 못해 선생님을 불러요.");
                }
                break;
            case APPROACHING:
                robot.stopApproach();
                detail = "다가가는 데 시간이 오래 걸려 멈췄어요.";
                comfort();
                break;
            case COMFORTING:
                startAlarm(null);
                break;
            default:
                break;
        }
    }

    private void approach() {
        stopVision();
        main.removeCallbacks(stepTimeout);
        phase = Phase.APPROACHING;
        message = "우는 친구에게 가고 있어요";
        robot.approachPerson();
        main.postDelayed(stepTimeout, APPROACH_TIMEOUT_MS);
        publish();
    }

    private void comfort() {
        main.removeCallbacks(stepTimeout);
        phase = Phase.COMFORTING;
        message = "친구에게 괜찮은지 물어보고 있어요";
        speak(COMFORT_TEXT);
        main.postDelayed(stepTimeout, SPEECH_TIMEOUT_MS);
        publish();
    }

    private void startAlarm(@Nullable String why) {
        boolean wasAlarm = phase == Phase.ALARM;
        stopVision();
        main.removeCallbacks(stepTimeout);
        main.removeCallbacks(deadline);
        if (phase == Phase.APPROACHING) robot.stopApproach();
        if (phase == Phase.TURNING || phase == Phase.CENTERING) robot.stopMovement();
        phase = Phase.ALARM;
        message = "선생님을 부르고 있어요";
        if (why != null) detail = why;
        if (wasAlarm) {
            publish();
            return;
        }
        alarm.start();
        main.removeCallbacks(repeatCall);
        main.post(repeatCall);
        reporter.alerted(incidentId, System.currentTimeMillis(), childConfirmed);
        Log.i(TAG, "알람 시작 (확인=" + childConfirmed + ")");
        publish();
    }

    private void stopEverything() {
        stopVision();
        main.removeCallbacks(stepTimeout);
        main.removeCallbacks(deadline);
        main.removeCallbacks(repeatCall);
        if (phase == Phase.APPROACHING) robot.stopApproach();
        if (phase == Phase.TURNING || phase == Phase.CENTERING) robot.stopMovement();
        robot.cancelSpeech();
        alarm.stop();
    }

    private void stopVision() {
        if (!visionOn) return;
        visionOn = false;
        vision.stop();
    }

    private void speak(String text) {
        spokenText = text;
        robot.speak(text);
    }

    private void publish() {
        Snapshot s = snapshot();
        for (Listener l : listeners) l.onCryResponse(s);
    }

    private String newIncidentId(long timeMs) {
        return "cry-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date(timeMs))
                + "-" + String.format(Locale.ROOT, "%04x", random.nextInt(0x10000));
    }
}
