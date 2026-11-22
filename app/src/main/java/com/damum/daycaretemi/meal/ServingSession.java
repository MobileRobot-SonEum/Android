package com.damum.daycaretemi.meal;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.damum.daycaretemi.robot.RobotController;
import com.damum.daycaretemi.safety.SafetyEventBus;

/**
 * 배식 진행 (화면과 분리된 상태 머신, 메인 스레드에서만 사용).
 * <pre>
 * SETUP ─완료(인원 N)→ SEARCHING → APPROACHING → ARRIVED ─고마워!→ TURNING(돌아서기) → SEARCHING …
 *                                                        └ N명째 고마워! → FINISHED
 * 놓침(재시도 2회 초과)·시간 초과 → PAUSED ─다시 찾기→ SEARCHING      멈춤·응급·화면 이탈 → STOPPED
 * </pre>
 * 아이를 구분하지 못하므로, 받은 아이에게 다시 가지 않도록 고마워! 뒤에 크게 돌아선 다음 새로 찾는다.
 * 받은 아이는 자리에 앉아 있도록 미리 안내해야 한다.
 */
public final class ServingSession {

    private static final String TAG = "Serving";

    public static final int MIN_CHILDREN = 1;
    public static final int MAX_CHILDREN = 30;
    /** 준비 단계 기본 안내 (화면은 이 문구가 아닐 때만 문제 메시지로 보여 준다) */
    public static final String SETUP_MESSAGE = "간식을 바구니에 담고, 받을 친구 수를 정해 주세요.";

    static final long APPROACH_TIMEOUT_MS = 45_000;
    static final long RETRY_DELAY_MS = 2_000;
    static final int MAX_RETRIES = 2;
    static final long TURN_TIMEOUT_MS = 6_000;
    static final long THANK_LOCK_MS = 1_500;
    static final int TURN_AWAY_DEGREES = 150;

    public enum Phase { SETUP, SEARCHING, APPROACHING, ARRIVED, TURNING, PAUSED, FINISHED, STOPPED }

    public static final class Snapshot {
        public final Phase phase;
        public final int total;
        public final int served;
        public final String message;
        public final boolean robotReady;

        Snapshot(Phase phase, int total, int served, String message, boolean robotReady) {
            this.phase = phase;
            this.total = total;
            this.served = served;
            this.message = message;
            this.robotReady = robotReady;
        }

        /** 아이가 "고마워!"를 누를 수 있는 단계 (도착 판정 전이라도 아이가 이미 집었으면 받아 준다) */
        public boolean canThank() {
            return phase == Phase.ARRIVED || phase == Phase.APPROACHING;
        }

        public boolean isServing() {
            return ServingSession.isServing(phase);
        }
    }

    public interface Listener {
        void onUpdated(Snapshot state);
    }

    private final RobotController robot;
    private final Listener ui;
    private final Handler main = new Handler(Looper.getMainLooper());

    private Phase phase = Phase.SETUP;
    private int total;
    private int served;
    private int retries;
    private long lastThankAt = -THANK_LOCK_MS;
    private String message = SETUP_MESSAGE;
    private boolean attached;

    private final Runnable approachTimeout = () -> {
        if (phase != Phase.SEARCHING && phase != Phase.APPROACHING) return;
        pause("친구에게 가지 못했어요. 선생님, 주변을 확인하고 '다시 찾기'를 눌러 주세요.");
    };
    private final Runnable retry = () -> {
        if (phase == Phase.SEARCHING) approachNext();
    };
    private final Runnable turnTimeout = this::afterTurn;

    private final RobotController.Listener robotListener = new RobotController.Listener() {
        @Override
        public void onReadyChanged(boolean ready) {
            if (!ready && isServing(phase)) {
                stop("temi 연결이 끊어져 배식을 멈췄어요.");
                return;
            }
            publish();
        }

        @Override
        public void onApproachStatus(RobotController.ApproachStatus status) {
            if (phase != Phase.SEARCHING && phase != Phase.APPROACHING) return;
            switch (status) {
                case SEARCHING:
                    phase = Phase.SEARCHING;
                    message = "간식을 받을 친구를 찾고 있어요.";
                    publish();
                    break;
                case APPROACHING:
                    phase = Phase.APPROACHING;
                    message = "친구에게 가고 있어요. 길을 비켜 주세요.";
                    publish();
                    break;
                case OBSTACLE:
                    message = "앞에 무언가 있어요. 길을 비켜 주세요.";
                    publish();
                    break;
                case ARRIVED:
                    arrived();
                    break;
                case LOST:
                    onLost();
                    break;
            }
        }

        @Override
        public void onTurnStatus(RobotController.MoveStatus status) {
            if (phase != Phase.TURNING) return;
            if (status == RobotController.MoveStatus.COMPLETE || status == RobotController.MoveStatus.ABORT) afterTurn();
        }
    };

    private final SafetyEventBus.Listener safetyListener = event -> {
        if (isServing(phase)) stop("응급 상황이 감지되어 배식을 멈췄어요.");
    };

    public ServingSession(RobotController robot, Listener ui) {
        this.robot = robot;
        this.ui = ui;
    }

    public void attach() {
        if (attached) return;
        attached = true;
        robot.addListener(robotListener);
        SafetyEventBus.get().subscribe(safetyListener);
        publish();
    }

    public void detach() {
        if (!attached) return;
        if (isServing(phase)) stop("화면을 벗어나 배식을 멈췄어요.");
        clearTimers();
        SafetyEventBus.get().unsubscribe(safetyListener);
        robot.removeListener(robotListener);
        attached = false;
    }

    /** 선생님이 "완료"를 누름: 인원 children명에게 나눠 주기 시작 */
    public void start(int children) {
        if (isServing(phase)) return;
        if (children < MIN_CHILDREN || children > MAX_CHILDREN) {
            message = "받을 친구 수를 " + MIN_CHILDREN + "~" + MAX_CHILDREN + "명으로 정해 주세요.";
            publish();
            return;
        }
        if (!robot.isReady()) {
            message = "temi가 연결되지 않았어요.";
            publish();
            return;
        }
        total = children;
        served = 0;
        retries = 0;
        try {
            robot.setCautiousNavigation(true);
        } catch (RuntimeException e) {
            // 따라가기 모드 속도는 goTo 속도 설정과 별개일 수 있음 → 실패해도 진행 (temi 실기기 확인 필요)
            Log.w(TAG, "조심 주행 설정 실패", e);
        }
        say("간식 나눠 줄게요! 친구들, 자리에 앉아서 기다려 주세요.");
        approachNext();
    }

    /** 아이가 간식(식판)을 하나 집고 "고마워!"를 누름. uptimeMs = SystemClock.uptimeMillis() (두 번 눌림 방지용) */
    public void thankYou(long uptimeMs) {
        if (phase != Phase.ARRIVED && phase != Phase.APPROACHING) return;
        if (uptimeMs - lastThankAt < THANK_LOCK_MS) return;
        lastThankAt = uptimeMs;
        clearTimers();
        safe(robot::stopApproach);
        served++;
        if (served >= total) {
            finish();
            return;
        }
        phase = Phase.TURNING;
        message = "고마워! 다음 친구에게 갈게요. (" + served + " / " + total + "명)";
        publish();
        say("천천히 맛있게 먹어! 다음 친구한테 갈게.");
        try {
            robot.turnBy(TURN_AWAY_DEGREES);   // 받은 아이 쪽을 등지고 새로 찾는다
        } catch (RuntimeException e) {
            Log.w(TAG, "돌아서기 실패", e);
        }
        main.postDelayed(turnTimeout, TURN_TIMEOUT_MS);
    }

    /** 선생님: 멈춘 뒤 다시 찾기 */
    public void resume() {
        if (phase != Phase.PAUSED) return;
        retries = 0;
        approachNext();
    }

    /** 선생님: 멈춤 버튼 (언제든) */
    public void stopByTeacher() {
        if (isServing(phase)) stop("선생님이 배식을 멈췄어요.");
        else {
            safe(robot::stopApproach);
            safe(robot::stopMovement);
        }
    }

    /** 끝난 뒤 처음(인원 설정)으로 */
    public void reset() {
        if (isServing(phase)) return;
        phase = Phase.SETUP;
        total = 0;
        served = 0;
        message = SETUP_MESSAGE;
        publish();
    }

    // ------------------------------------------------------------ 내부

    private void approachNext() {
        clearTimers();
        phase = Phase.SEARCHING;
        message = "간식을 받을 친구를 찾고 있어요. (" + served + " / " + total + "명)";
        publish();
        main.postDelayed(approachTimeout, APPROACH_TIMEOUT_MS);
        try {
            robot.approachPerson();
        } catch (RuntimeException e) {
            Log.e(TAG, "다가가기 시작 실패", e);
            pause("temi가 움직이지 못했어요. 선생님, 확인한 뒤 '다시 찾기'를 눌러 주세요.");
        }
    }

    private void arrived() {
        main.removeCallbacks(approachTimeout);
        retries = 0;
        phase = Phase.ARRIVED;
        message = "간식을 하나 가져가고 '고마워!'를 눌러 주세요.";
        publish();
        say("안녕! 간식 하나 가져가고, 고마워 버튼을 눌러 줘!");
    }

    private void onLost() {
        main.removeCallbacks(approachTimeout);
        if (retries < MAX_RETRIES) {
            retries++;
            phase = Phase.SEARCHING;
            message = "친구를 다시 찾아볼게요.";
            publish();
            main.postDelayed(retry, RETRY_DELAY_MS);
        } else {
            pause("친구를 찾지 못했어요. 선생님, 주변을 확인하고 '다시 찾기'를 눌러 주세요.");
        }
    }

    private void afterTurn() {
        main.removeCallbacks(turnTimeout);
        if (phase == Phase.TURNING) approachNext();
    }

    private void pause(String reason) {
        clearTimers();
        safe(robot::stopApproach);
        safe(robot::stopMovement);
        phase = Phase.PAUSED;
        message = reason;
        publish();
    }

    private void stop(String reason) {
        clearTimers();
        safe(robot::stopApproach);
        safe(robot::stopMovement);
        safe(robot::cancelSpeech);
        restoreNavigation();
        phase = Phase.STOPPED;
        message = reason + " (" + served + " / " + total + "명 받음)";
        publish();
    }

    private void finish() {
        clearTimers();
        safe(robot::stopApproach);
        restoreNavigation();
        phase = Phase.FINISHED;
        message = "모든 친구에게 나눠 줬어요! (" + served + " / " + total + "명)";
        publish();
        say("친구들 모두 받았어요! 맛있게 먹어요!");
    }

    private void restoreNavigation() {
        try {
            robot.setCautiousNavigation(false);
        } catch (RuntimeException e) {
            Log.w(TAG, "주행 설정 복원 실패", e);
        }
    }

    private void clearTimers() {
        main.removeCallbacks(approachTimeout);
        main.removeCallbacks(retry);
        main.removeCallbacks(turnTimeout);
    }

    private void say(String text) {
        try {
            robot.speak(text);
        } catch (RuntimeException e) {
            Log.w(TAG, "말하기 실패", e);
        }
    }

    private static void safe(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException e) {
            Log.w(TAG, "로봇 명령 실패", e);
        }
    }

    private void publish() {
        ui.onUpdated(new Snapshot(phase, total, served, message, robot.isReady()));
    }

    static boolean isServing(Phase p) {
        return p == Phase.SEARCHING || p == Phase.APPROACHING || p == Phase.ARRIVED
                || p == Phase.TURNING || p == Phase.PAUSED;
    }
}
