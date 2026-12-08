package com.damum.daycaretemi.meal;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.damum.daycaretemi.robot.RobotController;
import com.damum.daycaretemi.safety.SafetyEventBus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 식탁 순회 배식 (화면과 분리된 상태 머신, 메인 스레드에서만 사용). Android UI 없음 → verification/에서 시험.
 * <pre>
 * SETUP ─출발(식탁 목록)→ MOVING(식탁 i) ─도착→ AT_TABLE ─고마워 × 식탁 인원(또는 선생님 '다음 식탁')→ MOVING(식탁 i+1) …
 *       마지막 식탁 뒤 → RETURNING(돌아갈 곳, 선택) → FINISHED
 * 이동 실패(재시도 1회 초과)·시간 초과 → PAUSED ─다시 가기→ MOVING / ─다음 식탁→ 건너뜀
 * 멈춤·응급·temi 연결 끊김·화면 이탈 → STOPPED
 * </pre>
 * <b>중복 방지:</b> 아이를 구분하지 않는다. 저장된 식탁 위치를 순서대로 한 번씩만 가고, 각 식탁에서는 그 식탁 인원만큼
 * "고마워!"가 눌리면 다음으로 간다. 같은 식탁으로 되돌아가지 않는다.
 * 식탁 위치는 temi에 저장한 위치 이름(temi 앱에서 저장). 이 클래스는 목록에 있는지만 확인한다.
 */
public final class TableServingSession {

    private static final String TAG = "TableServing";

    public static final int MIN_PER_TABLE = 1;
    public static final int MAX_PER_TABLE = 30;
    public static final int MAX_TABLES = 20;
    public static final String SETUP_MESSAGE = "식탁을 고르고 식탁마다 친구 수를 정한 뒤 '출발'을 눌러 주세요.";

    static final long MOVE_TIMEOUT_MS = 120_000;
    static final long RETRY_DELAY_MS = 2_000;
    static final int MAX_MOVE_RETRIES = 1;
    /** 식탁에서 아무도 "고마워!"를 안 누르면 선생님에게 '다음 식탁'을 권하는 시간 */
    static final long TABLE_IDLE_MS = 30_000;
    static final long THANK_LOCK_MS = 1_500;

    public enum Phase { SETUP, MOVING, AT_TABLE, RETURNING, PAUSED, FINISHED, STOPPED }

    /** 식탁 하나: temi 저장 위치 이름 + 그 식탁 친구 수 */
    public static final class Table {
        public final String location;
        public final int children;

        public Table(String location, int children) {
            this.location = location == null ? "" : location.trim();
            this.children = children;
        }
    }

    public static final class Snapshot {
        public final Phase phase;
        public final List<Table> tables;
        /** 지금(또는 마지막) 식탁 번호 (0부터). 시작 전이면 -1 */
        public final int index;
        public final int servedAtTable;
        public final int servedTotal;
        public final int total;
        public final String message;
        public final boolean robotReady;
        /** 식탁별 받은 수 (tables와 같은 순서) */
        public final List<Integer> servedPerTable;
        /** 식탁별 건너뜀 여부: 못 가서 건너뛰었거나, 덜 받았는데 선생님이 '다음 식탁'을 누름 */
        public final List<Boolean> skipped;

        Snapshot(Phase phase, List<Table> tables, int index, int servedAtTable, int servedTotal, int total,
                 String message, boolean robotReady, List<Integer> servedPerTable, List<Boolean> skipped) {
            this.servedPerTable = servedPerTable;
            this.skipped = skipped;
            this.phase = phase;
            this.tables = tables;
            this.index = index;
            this.servedAtTable = servedAtTable;
            this.servedTotal = servedTotal;
            this.total = total;
            this.message = message;
            this.robotReady = robotReady;
        }

        public Table current() {
            return index >= 0 && index < tables.size() ? tables.get(index) : null;
        }

        /** 아이가 "고마워!"를 누를 수 있는 단계 (식탁에 도착해 있을 때만) */
        public boolean canThank() {
            return phase == Phase.AT_TABLE;
        }

        /** 선생님 '다음 식탁' (식탁에서 기다리는 중이거나, 못 가고 멈췄을 때 건너뛰기) */
        public boolean canSkip() {
            return phase == Phase.AT_TABLE || (phase == Phase.PAUSED && index < tables.size());
        }

        public boolean isServing() {
            return TableServingSession.isServing(phase);
        }
    }

    public interface Listener {
        void onUpdated(Snapshot state);
    }

    private final RobotController robot;
    private final Listener ui;
    private final Handler main = new Handler(Looper.getMainLooper());

    private Phase phase = Phase.SETUP;
    private List<Table> tables = Collections.emptyList();
    private String home;          // 끝나고 돌아갈 위치 (null이면 그 자리에서 끝)
    private int index = -1;       // 지금 식탁. tables.size()면 돌아가는 중
    private int servedAtTable;
    private int servedTotal;
    private int total;
    private int moveRetries;
    private int[] servedBy = new int[0];
    private boolean[] skippedBy = new boolean[0];
    private String item = "간식";
    private String target;        // 지금 goTo 중인 위치 이름
    private long lastThankAt = -THANK_LOCK_MS;
    private String message = SETUP_MESSAGE;
    private boolean attached;

    private final Runnable moveTimeout = () -> {
        if (phase != Phase.MOVING && phase != Phase.RETURNING) return;
        pause(where() + "에 가지 못했어요. 선생님, 길을 확인하고 '다시 가기' 또는 '다음 식탁'을 눌러 주세요.");
    };
    private final Runnable retryMove = () -> {
        if (phase == Phase.MOVING || phase == Phase.RETURNING) moveTo(target);
    };
    private final Runnable tableIdle = () -> {
        if (phase != Phase.AT_TABLE) return;
        message = tableName() + "에서 기다리는 중이에요. 다 받았으면 선생님이 '다음 식탁'을 눌러 주세요. ("
                + servedAtTable + " / " + current().children + "명)";
        publish();
    };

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
        public void onGoToStatus(String location, RobotController.MoveStatus status, String detail) {
            if ((phase != Phase.MOVING && phase != Phase.RETURNING) || target == null
                    || location == null || !target.equalsIgnoreCase(location.trim())) return;
            switch (status) {
                case COMPLETE:
                    main.removeCallbacks(moveTimeout);
                    if (phase == Phase.RETURNING) finish();
                    else arriveAtTable();
                    break;
                case ABORT:
                    onMoveFailed();
                    break;
                case OBSTACLE:
                    message = "앞에 무언가 있어요. 길을 비켜 주세요.";
                    publish();
                    break;
                default:
                    break;
            }
        }
    };

    private final SafetyEventBus.Listener safetyListener = event -> {
        if (isServing(phase)) stop("응급 상황이 감지되어 배식을 멈췄어요.");
    };

    public TableServingSession(RobotController robot, Listener ui) {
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

    /**
     * 선생님이 '출발'을 누름.
     * @param plan 순서대로 갈 식탁들 (temi 저장 위치 이름 + 친구 수)
     * @param homeLocation 다 돌고 돌아갈 위치 (null·빈 값이면 마지막 식탁에서 끝)
     */
    public void start(List<Table> plan, String homeLocation) {
        start(plan, homeLocation, "간식");
    }

    /** @param itemName 말할 때 쓰는 이름: "간식" 또는 "식판" */
    public void start(List<Table> plan, String homeLocation, String itemName) {
        if (isServing(phase)) return;
        String problem = validate(plan, homeLocation);
        if (problem != null) {
            message = problem;
            publish();
            return;
        }
        try {
            robot.setCautiousNavigation(true);
        } catch (IllegalStateException e) {
            // RobotController 규칙: 조심 주행을 켜지 못하면 이동하지 않는다 (아이들 사이를 다니므로)
            message = "조심 주행을 켜지 못해 출발하지 않았어요. temi 설정에서 이 앱의 권한을 확인해 주세요.";
            publish();
            return;
        } catch (RuntimeException e) {
            Log.w(TAG, "조심 주행 설정 실패", e);
        }
        tables = Collections.unmodifiableList(new ArrayList<>(plan));
        servedBy = new int[tables.size()];
        skippedBy = new boolean[tables.size()];
        item = itemName == null || itemName.isEmpty() ? "간식" : itemName;
        home = homeLocation == null || homeLocation.trim().isEmpty() ? null : homeLocation.trim();
        total = 0;
        for (Table t : tables) total += t.children;
        servedTotal = 0;
        say(item + " 나눠 줄게요! 친구들, 자리에 앉아서 기다려 주세요.");
        goToTable(0);
    }

    /** 아이가 간식을 하나 집고 "고마워!"를 누름. uptimeMs = SystemClock.uptimeMillis() (두 번 눌림 방지) */
    public void thankYou(long uptimeMs) {
        if (phase != Phase.AT_TABLE) return;
        if (uptimeMs - lastThankAt < THANK_LOCK_MS) return;
        lastThankAt = uptimeMs;
        servedAtTable++;
        servedTotal++;
        servedBy[index] = servedAtTable;
        main.removeCallbacks(tableIdle);
        if (servedAtTable >= current().children) {
            boolean last = index + 1 >= tables.size();
            say("고마워! " + tableName() + " 친구들 다 받았어." + (last ? "" : " 다음 식탁으로 갈게!"));
            nextTable();
            return;
        }
        main.postDelayed(tableIdle, TABLE_IDLE_MS);
        message = tableName() + ": " + servedAtTable + " / " + current().children + "명 받았어요.";
        publish();
    }

    /** 선생님 '다음 식탁': 식탁에서 기다리는 중(덜 받았어도) 또는 멈춘 식탁을 건너뜀 */
    public void skipTable() {
        if (phase == Phase.AT_TABLE || (phase == Phase.PAUSED && index < tables.size())) {
            if (servedAtTable < current().children) skippedBy[index] = true;
            nextTable();
        }
    }

    /** 선생님 '다시 가기': 멈춘 이동을 다시 시도 */
    public void resume() {
        if (phase != Phase.PAUSED) return;
        moveRetries = 0;
        if (index >= tables.size()) startReturn();
        else goToTable(index);
    }

    /** 선생님 멈춤 버튼 (언제든) */
    public void stopByTeacher() {
        if (isServing(phase)) stop("선생님이 배식을 멈췄어요.");
        else safe(robot::stopMovement);
    }

    /** 끝난 뒤 처음(설정)으로 */
    public void reset() {
        if (isServing(phase)) return;
        phase = Phase.SETUP;
        tables = Collections.emptyList();
        servedBy = new int[0];
        skippedBy = new boolean[0];
        index = -1;
        servedAtTable = 0;
        servedTotal = 0;
        total = 0;
        message = SETUP_MESSAGE;
        publish();
    }

    /** 출발 전 검사. 문제가 있으면 화면에 보일 문장, 없으면 null */
    String validate(List<Table> plan, String homeLocation) {
        if (!robot.isReady()) return "temi가 연결되지 않았어요.";
        if (plan == null || plan.isEmpty()) return "갈 식탁을 하나 이상 골라 주세요.";
        if (plan.size() > MAX_TABLES) return "식탁은 " + MAX_TABLES + "곳까지 고를 수 있어요.";
        List<String> saved = new ArrayList<>();
        try {
            for (String s : robot.getLocations()) saved.add(s.trim().toLowerCase(Locale.ROOT));
        } catch (RuntimeException e) {
            Log.w(TAG, "위치 목록 읽기 실패", e);
        }
        List<String> seen = new ArrayList<>();
        for (Table t : plan) {
            if (t.location.isEmpty()) return "이름이 빈 식탁이 있어요.";
            String key = t.location.toLowerCase(Locale.ROOT);
            if (seen.contains(key)) return "'" + t.location + "'을(를) 두 번 골랐어요. 식탁은 한 번씩만 갈 수 있어요.";
            seen.add(key);
            if (!saved.contains(key)) return "temi에 '" + t.location + "' 위치가 저장돼 있지 않아요.";
            if (t.children < MIN_PER_TABLE || t.children > MAX_PER_TABLE)
                return "'" + t.location + "' 친구 수를 " + MIN_PER_TABLE + "~" + MAX_PER_TABLE + "명으로 정해 주세요.";
        }
        if (homeLocation != null && !homeLocation.trim().isEmpty()
                && !saved.contains(homeLocation.trim().toLowerCase(Locale.ROOT)))
            return "temi에 돌아갈 위치 '" + homeLocation.trim() + "'이(가) 저장돼 있지 않아요.";
        return null;
    }

    // ------------------------------------------------------------ 내부

    private void goToTable(int i) {
        clearTimers();
        index = i;
        servedAtTable = 0;
        moveRetries = 0;
        phase = Phase.MOVING;
        message = ro(tableName()) + " 가고 있어요. 길을 비켜 주세요. (" + (i + 1) + " / " + tables.size() + "번째 식탁)";
        publish();
        moveTo(current().location);
    }

    private void moveTo(String location) {
        target = location;
        main.removeCallbacks(moveTimeout);
        main.postDelayed(moveTimeout, MOVE_TIMEOUT_MS);
        try {
            robot.goTo(location);
        } catch (RuntimeException e) {
            Log.e(TAG, "이동 시작 실패", e);
            pause("temi가 움직이지 못했어요. 선생님, 확인한 뒤 '다시 가기'를 눌러 주세요.");
        }
    }

    private void arriveAtTable() {
        clearTimers();
        phase = Phase.AT_TABLE;
        lastThankAt = -THANK_LOCK_MS;
        message = tableName() + "에 왔어요. " + item + "을 하나씩 가져가고 '고마워!'를 눌러 주세요. (0 / "
                + current().children + "명)";
        publish();
        say(tableName() + " 친구들, " + item + " 하나씩 가져가고 고마워 버튼을 눌러 줘!");
        main.postDelayed(tableIdle, TABLE_IDLE_MS);
    }

    private void nextTable() {
        clearTimers();
        if (index + 1 < tables.size()) goToTable(index + 1);
        else startReturn();
    }

    private void startReturn() {
        index = tables.size();
        if (home == null) {
            finish();
            return;
        }
        clearTimers();
        moveRetries = 0;
        phase = Phase.RETURNING;
        message = "다 나눠 줬어요. " + ro(home) + " 돌아가고 있어요.";
        publish();
        moveTo(home);
    }

    private void onMoveFailed() {
        main.removeCallbacks(moveTimeout);
        if (moveRetries < MAX_MOVE_RETRIES) {
            moveRetries++;
            message = where() + "에 다시 가 볼게요.";
            publish();
            main.postDelayed(retryMove, RETRY_DELAY_MS);
        } else {
            pause(where() + "에 가지 못했어요. 선생님, 길을 확인하고 '다시 가기' 또는 '다음 식탁'을 눌러 주세요.");
        }
    }

    private void pause(String reason) {
        clearTimers();
        safe(robot::stopMovement);
        phase = Phase.PAUSED;
        message = reason;
        publish();
    }

    private void stop(String reason) {
        clearTimers();
        safe(robot::stopMovement);
        safe(robot::cancelSpeech);
        restoreNavigation();
        phase = Phase.STOPPED;
        message = reason + " (" + servedTotal + " / " + total + "명 받음)";
        publish();
    }

    private void finish() {
        clearTimers();
        restoreNavigation();
        phase = Phase.FINISHED;
        message = "식탁 " + tables.size() + "곳을 다 돌았어요! (" + servedTotal + " / " + total + "명 받음)";
        publish();
        say("친구들 모두 맛있게 먹어요!");
    }

    private Table current() {
        return index >= 0 && index < tables.size() ? tables.get(index) : null;
    }

    private String tableName() {
        Table t = current();
        return t == null ? "" : t.location;
    }

    private String where() {
        return index >= tables.size() ? String.valueOf(home) : tableName();
    }

    /** "식탁1" → "식탁1로", "놀이방" → "놀이방으로", "home base" → "home base(으)로" */
    public static String ro(String place) {
        if (place == null || place.isEmpty()) return "";
        char c = place.charAt(place.length() - 1);
        if (c >= '0' && c <= '9') return place + ("360".indexOf(c) >= 0 ? "으로" : "로");   // 삼·육·영 → 으로 (일·칠·팔은 ㄹ받침이라 로)
        if (c < 0xAC00 || c > 0xD7A3) return place + "(으)로";
        int jong = (c - 0xAC00) % 28;
        return place + (jong == 0 || jong == 8 ? "로" : "으로");
    }

    private void restoreNavigation() {
        try {
            robot.setCautiousNavigation(false);
        } catch (RuntimeException e) {
            Log.w(TAG, "주행 설정 복원 실패", e);
        }
    }

    private void clearTimers() {
        main.removeCallbacks(moveTimeout);
        main.removeCallbacks(retryMove);
        main.removeCallbacks(tableIdle);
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
        List<Integer> served = new ArrayList<>();
        List<Boolean> skipped = new ArrayList<>();
        for (int i = 0; i < servedBy.length; i++) {
            served.add(servedBy[i]);
            skipped.add(skippedBy[i]);
        }
        ui.onUpdated(new Snapshot(phase, tables, index, servedAtTable, servedTotal, total, message, robot.isReady(),
                Collections.unmodifiableList(served), Collections.unmodifiableList(skipped)));
    }

    static boolean isServing(Phase p) {
        return p == Phase.MOVING || p == Phase.AT_TABLE || p == Phase.RETURNING || p == Phase.PAUSED;
    }
}
