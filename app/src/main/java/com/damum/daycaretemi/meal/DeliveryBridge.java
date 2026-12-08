package com.damum.daycaretemi.meal;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.damum.daycaretemi.robot.RobotController;
import com.damum.daycaretemi.server.CommandRunner;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * 서버 start_delivery 명령 ↔ 식탁 순회 배식 화면 연결 (DaycareApp이 하나 만들어 ControlChannel에 넣는다). 메인 스레드.
 * <ul>
 *   <li>tables가 오면 그 식탁·인원 (temi에 없는 식탁이면 rejected)</li>
 *   <li>count만 오면 저장된 식탁 설정을 쓴다: 식탁이 1곳이면 그 인원 = count, 여러 곳이면 그대로 두고 확인 창에서 차이를 보인다.
 *       저장된 설정이 없으면 rejected("식탁 설정이 없어요")</li>
 *   <li>배식 화면을 확인 모드로 연다 → 화면이 progress(waiting_confirm) → 선생님 '시작' → progress(serving) … → result</li>
 * </ul>
 * '가까운 친구에게' 방식은 명령으로 열지 않는다(메뉴에서 직접 고를 때만).
 */
public final class DeliveryBridge implements CommandRunner.LongTask {

    private static final String TAG = "DeliveryBridge";
    static final String EXTRA_COMMAND_ID = "delivery_command_id";
    private static final String HOME = "home base";
    /** 화면이 이 시간 안에 요청을 받아 가지 않으면 실패 (앱이 뒤에 가려져 화면을 못 연 경우) */
    private static final long CLAIM_TIMEOUT_MS = 10_000;

    private static DeliveryBridge instance;

    /** 배식 화면이 받아 가는 요청 */
    static final class Request {
        final String commandId;
        /** "간식" / "식판" */
        final String itemName;
        /** 식탁(temi 저장 이름) → 인원, 순서 = 가는 순서 */
        final LinkedHashMap<String, Integer> plan;
        /** 선생님이 말한 총 인원 (count로 왔을 때). tables로 왔으면 null */
        final Integer requestedCount;
        final boolean returnHome;

        Request(String commandId, String itemName, LinkedHashMap<String, Integer> plan, Integer requestedCount,
                boolean returnHome) {
            this.commandId = commandId;
            this.itemName = itemName;
            this.plan = plan;
            this.requestedCount = requestedCount;
            this.returnHome = returnHome;
        }
    }

    /** 확인·배식 중인 화면 (취소 알림용) */
    interface Screen {
        void onRemoteCancelled(Request request, String reason);
    }

    private final Context appContext;
    private final RobotController robot;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Request pending;
    private boolean claimed;
    private CommandRunner.TaskCallback callback;
    private Screen screen;
    /** 화면에서 직접 시작한 배식이 진행 중 (명령이 오면 BUSY로 거절) */
    private boolean localServing;

    private final Runnable claimTimeout = () -> {
        if (pending != null && !claimed) finish(pending, CommandRunner.FAILED, "배식 화면을 열지 못했어요", "NO_SCREEN", null);
    };

    public DeliveryBridge(Context context, RobotController robot) {
        this.appContext = context.getApplicationContext();
        this.robot = robot;
        instance = this;
    }

    static DeliveryBridge get() {
        return instance;
    }

    // ------------------------------------------------------------ CommandRunner.LongTask

    @Override
    public void start(CommandRunner.Command c, CommandRunner.TaskCallback cb) {
        if (pending != null || localServing) {
            cb.finish(CommandRunner.REJECTED, "이미 배식 중이거나 확인을 기다리는 중이에요", "BUSY", null);
            return;
        }
        JSONObject args;
        try {
            args = new JSONObject(c.argsJson);
        } catch (JSONException e) {
            cb.finish(CommandRunner.REJECTED, "인자를 읽지 못했어요", "BAD_ARGS", null);
            return;
        }
        String item = "meal".equals(args.optString("kind")) ? "식판" : "간식";
        List<String> saved = new ArrayList<>();
        try {
            for (String s : robot.getLocations()) if (s != null && !s.trim().isEmpty()) saved.add(s.trim());
        } catch (RuntimeException e) {
            Log.w(TAG, "위치 목록 읽기 실패", e);
        }

        LinkedHashMap<String, Integer> plan = new LinkedHashMap<>();
        Integer requested = null;
        JSONArray tables = args.optJSONArray("tables");
        if (tables != null && tables.length() > 0) {
            List<String> missing = new ArrayList<>();
            for (int i = 0; i < tables.length(); i++) {
                JSONObject t = tables.optJSONObject(i);
                if (t == null) continue;
                String loc = t.optString("location", t.optString("name"));
                String match = TablePlanStore.match(saved, loc);
                if (match == null || match.equalsIgnoreCase(HOME)) missing.add(t.optString("name", loc));
                else plan.put(match, Math.max(1, Math.min(TableServingSession.MAX_PER_TABLE, t.optInt("count", 1))));
            }
            if (!missing.isEmpty()) {
                cb.finish(CommandRunner.REJECTED, "temi에 없는 식탁: " + android.text.TextUtils.join(", ", missing),
                        "UNKNOWN_TABLE", null);
                return;
            }
        } else if (args.has("count")) {
            requested = args.optInt("count", 0);
            List<String> tablesOnly = new ArrayList<>();
            for (String s : saved) if (!s.equalsIgnoreCase(HOME)) tablesOnly.add(s);
            plan = TablePlanStore.load(appContext, tablesOnly);
            if (plan.isEmpty()) {
                cb.finish(CommandRunner.REJECTED, "식탁 설정이 없어요. temi 배식 화면에서 식탁을 먼저 골라 주세요",
                        "NO_TABLE_PLAN", null);
                return;
            }
            if (plan.size() == 1) {
                String only = plan.keySet().iterator().next();
                plan.put(only, Math.max(1, Math.min(TableServingSession.MAX_PER_TABLE, requested)));
            }
        } else {
            cb.finish(CommandRunner.REJECTED, "인원(count 또는 tables)이 없어요", "BAD_ARGS", null);
            return;
        }

        boolean hasHome = TablePlanStore.match(saved, HOME) != null;
        pending = new Request(c.id, item, plan, requested, hasHome && TablePlanStore.returnHome(appContext));
        claimed = false;
        callback = cb;
        main.postDelayed(claimTimeout, CLAIM_TIMEOUT_MS);
        Log.i(TAG, "배식 확인 화면 열기: 식탁 " + plan.size() + "곳" + (requested != null ? " (총 인원 지정)" : ""));
        Intent intent = new Intent(appContext, TableServingActivity.class)
                .putExtra(EXTRA_COMMAND_ID, c.id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        appContext.startActivity(intent);
    }

    @Override
    public void cancel(CommandRunner.Command c, String reason) {
        Request r = pending;
        if (r == null || !r.commandId.equals(c.id)) return;
        clear();
        if (screen != null) screen.onRemoteCancelled(r, reason);
    }

    // ------------------------------------------------------------ 배식 화면이 부르는 것

    /** 화면이 명령 id로 요청을 받아 간다 (한 번만) */
    Request take(String commandId) {
        if (pending == null || claimed || !pending.commandId.equals(commandId)) return null;
        claimed = true;
        main.removeCallbacks(claimTimeout);
        return pending;
    }

    void progress(Request r, String status, JSONObject detail) {
        if (r != pending || callback == null) return;
        callback.progress(status, detail == null ? null : detail.toString());
    }

    void finish(Request r, String status, String message, String code, JSONObject extra) {
        if (r != pending || callback == null) return;
        CommandRunner.TaskCallback cb = callback;
        clear();
        cb.finish(status, message, code, extra == null ? null : extra.toString());
    }

    boolean isActive(Request r) {
        return r != null && r == pending;
    }

    void setScreen(Screen s) {
        screen = s;
    }

    /** 화면에서 직접(메뉴로) 시작한 배식 중이면 true → 서버 배식 명령은 BUSY로 거절 */
    void setLocalServing(boolean serving) {
        localServing = serving;
    }

    private void clear() {
        main.removeCallbacks(claimTimeout);
        pending = null;
        claimed = false;
        callback = null;
    }
}
