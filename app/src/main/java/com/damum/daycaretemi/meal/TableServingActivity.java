package com.damum.daycaretemi.meal;

import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.damum.daycaretemi.DaycareApp;
import com.damum.daycaretemi.FlavorModule;
import com.damum.daycaretemi.R;
import com.damum.daycaretemi.robot.RobotController;
import com.damum.daycaretemi.server.CommandRunner;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 식탁 순회 배식 화면 (배식 → 식탁 순회). 상태는 {@link TableServingSession}.
 * <ul>
 *   <li>설정: temi에 저장된 위치 목록에서 식탁을 가는 순서대로 누르고(번호가 붙음, 다시 누르면 빠짐), 식탁마다 친구 수를 정한다.
 *       마지막 설정은 기기에 저장해 두었다가 다음에 그대로 불러온다(위치가 아직 있을 때만).</li>
 *   <li>순회: 식탁에 도착하면 아이가 하나씩 가져가고 "고마워!". 식탁 인원만큼 눌리면 다음 식탁.
 *       선생님은 '다음 식탁'(덜 받았어도 넘어감·못 간 식탁 건너뛰기), '다시 가기', 멈춤.</li>
 * </ul>
 * 식탁 위치 이름은 temi 앱에서 저장한 이름 그대로 쓴다("home base"는 돌아갈 곳으로만).
 * <p><b>서버 배식 명령(선생님 AI)으로 열리면 확인 모드:</b> {@link DeliveryBridge}가 채운 식탁·인원과
 * "간식 배식을 시작할까요?"를 보이고(말한 인원과 식탁 합계가 다르면 강조, −/+로 수정 가능) 시작 / 취소.
 * 서버에는 progress(waiting_confirm → serving: 식탁마다) → result(completed: 식탁별 받은 수·건너뛴 식탁 / rejected: 취소 /
 * failed: 멈춤·응급·화면 이탈)를 보낸다.
 */
public final class TableServingActivity extends AppCompatActivity implements DeliveryBridge.Screen {

    private static final String HOME = "home base";
    private static final int DEFAULT_PER_TABLE = TablePlanStore.DEFAULT_PER_TABLE;

    private RobotController robot;
    private TableServingSession session;

    private View setupPanel, servingPanel;
    private LinearLayout locationList;
    private TextView planSummary, planRoute, setupMessage;
    private TextView tableName, tableProgress, overallProgress, servingMessage;
    private TextView thankButton, nextButton, resumeButton, againButton, stopButton;
    private CheckBox checkReturn;
    private TextView confirmTitle, confirmMismatch, btnStart, btnCancelRemote;

    /** 서버 배식 명령으로 열린 확인·진행 중 요청 (없으면 null) */
    private DeliveryBridge.Request remote;
    private boolean remoteStarted;
    private String lastProgressKey;
    private String itemName = "간식";

    /** temi에 저장된 위치 (home base 제외, 이름순) */
    private final List<String> locations = new ArrayList<>();
    /** 고른 식탁: 위치 이름 → 친구 수, 넣은 순서 = 가는 순서 */
    private final LinkedHashMap<String, Integer> picked = new LinkedHashMap<>();
    private boolean hasHome;
    private boolean restored;

    private final RobotController.Listener locationListener = new RobotController.Listener() {
        @Override
        public void onReadyChanged(boolean ready) {
            if (ready) loadLocations();
        }

        @Override
        public void onLocationsUpdated(List<String> list) {
            loadLocations();
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_table_serving);
        robot = DaycareApp.robot(this);
        session = new TableServingSession(robot, this::render);

        setupPanel = findViewById(R.id.setup_panel);
        servingPanel = findViewById(R.id.serving_panel);
        locationList = findViewById(R.id.location_list);
        planSummary = findViewById(R.id.plan_summary);
        planRoute = findViewById(R.id.plan_route);
        setupMessage = findViewById(R.id.setup_message);
        checkReturn = findViewById(R.id.check_return);
        tableName = findViewById(R.id.table_name);
        tableProgress = findViewById(R.id.table_progress);
        overallProgress = findViewById(R.id.overall_progress);
        servingMessage = findViewById(R.id.serving_message);
        thankButton = findViewById(R.id.btn_thank);
        nextButton = findViewById(R.id.btn_next);
        resumeButton = findViewById(R.id.btn_resume);
        againButton = findViewById(R.id.btn_again);
        stopButton = findViewById(R.id.btn_stop);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());   // onStop에서 detach → 순회 중이면 멈춤
        findViewById(R.id.btn_start).setOnClickListener(v -> startRoute());
        findViewById(R.id.btn_reload).setOnClickListener(v -> loadLocations());
        thankButton.setOnClickListener(v -> session.thankYou(SystemClock.uptimeMillis()));
        nextButton.setOnClickListener(v -> session.skipTable());
        resumeButton.setOnClickListener(v -> session.resume());
        againButton.setOnClickListener(v -> {
            itemName = "간식";
            session.reset();
        });
        stopButton.setOnClickListener(v -> session.stopByTeacher());
        checkReturn.setOnCheckedChangeListener((b, on) -> savePlan());
        confirmTitle = findViewById(R.id.confirm_title);
        confirmMismatch = findViewById(R.id.confirm_mismatch);
        btnStart = findViewById(R.id.btn_start);
        btnCancelRemote = findViewById(R.id.btn_cancel_remote);
        btnCancelRemote.setOnClickListener(v -> cancelRemote("선생님이 취소함"));
        FlavorModule.attachDevTools(this, findViewById(R.id.dev_container));
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    // ------------------------------------------------------------ 서버 배식 명령 (확인 모드)

    private void handleIntent(Intent intent) {
        String id = intent == null ? null : intent.getStringExtra(DeliveryBridge.EXTRA_COMMAND_ID);
        DeliveryBridge bridge = DeliveryBridge.get();
        if (id == null || bridge == null) return;
        DeliveryBridge.Request r = bridge.take(id);
        if (r == null) return;
        if (lastSnapshot != null && lastSnapshot.isServing()) {
            bridge.finish(r, CommandRunner.REJECTED, "이미 배식 중이에요", "BUSY", null);
            return;
        }
        if (lastSnapshot != null && lastSnapshot.phase != TableServingSession.Phase.SETUP) session.reset();
        remote = r;
        remoteStarted = false;
        lastProgressKey = null;
        itemName = r.itemName;
        picked.clear();
        picked.putAll(r.plan);
        restored = true;   // 저장된 설정으로 덮어쓰지 않게
        checkReturn.setChecked(r.returnHome);
        renderConfirm();
        renderLocations();
        bridge.progress(r, "waiting_confirm", planJson());
        robotSay(itemName + " 배식을 시작할까요? 선생님, 화면에서 시작을 눌러 주세요.");
    }

    private void renderConfirm() {
        boolean on = remote != null && !remoteStarted;
        confirmTitle.setVisibility(on ? View.VISIBLE : View.GONE);
        btnCancelRemote.setVisibility(on ? View.VISIBLE : View.GONE);
        btnStart.setText(on ? R.string.table_confirm_start : R.string.table_start);
        if (on) confirmTitle.setText(itemName + " 배식을 시작할까요?");
        renderSummary();
    }

    private void cancelRemote(String reason) {
        DeliveryBridge.Request r = remote;
        if (r == null || remoteStarted) return;
        remote = null;
        DeliveryBridge bridge = DeliveryBridge.get();
        if (bridge != null) bridge.finish(r, CommandRunner.REJECTED, reason, "CANCELED", null);
        restored = false;
        renderConfirm();
        loadLocations();   // 저장된 설정으로 돌아감
    }

    /** stop 명령·시간 초과 (서버 결과는 이미 보냄) */
    @Override
    public void onRemoteCancelled(DeliveryBridge.Request r, String reason) {
        if (r != remote) return;
        boolean started = remoteStarted;
        remote = null;
        if (started) session.stopByTeacher();
        else {
            restored = false;
            renderConfirm();
            loadLocations();
        }
    }

    /** 확인·진행 상태를 서버로 (식탁·받은 수가 바뀔 때만) */
    private void reportRemote(TableServingSession.Snapshot s) {
        DeliveryBridge bridge = DeliveryBridge.get();
        if (remote == null || bridge == null || !bridge.isActive(remote)) return;
        if (s.phase == TableServingSession.Phase.SETUP) return;   // 출발 검사 실패: 확인 창 그대로
        remoteStarted = true;
        renderConfirm();
        if (s.phase == TableServingSession.Phase.FINISHED || s.phase == TableServingSession.Phase.STOPPED) {
            JSONObject extra = resultJson(s);
            DeliveryBridge.Request r = remote;
            remote = null;
            if (s.phase == TableServingSession.Phase.FINISHED) {
                bridge.finish(r, CommandRunner.COMPLETED, summary(s), null, extra);
            } else {
                bridge.finish(r, CommandRunner.FAILED, s.message, "STOPPED", extra);
            }
            return;
        }
        String key = s.phase + "/" + s.index + "/" + s.servedAtTable;
        if (key.equals(lastProgressKey)) return;
        lastProgressKey = key;
        try {
            TableServingSession.Table t = s.current();
            JSONObject d = new JSONObject()
                    .put("phase", s.phase.name().toLowerCase(Locale.ROOT))
                    .put("index", s.index).put("tables", s.tables.size())
                    .put("served_at_table", s.servedAtTable)
                    .put("served_total", s.servedTotal).put("total", s.total);
            if (t != null) d.put("table", t.location).put("table_count", t.children);
            bridge.progress(remote, "serving", d);
        } catch (JSONException ignored) {
        }
    }

    private static String summary(TableServingSession.Snapshot s) {
        StringBuilder skipped = new StringBuilder();
        for (int i = 0; i < s.tables.size(); i++)
            if (s.skipped.get(i)) skipped.append(skipped.length() == 0 ? "" : ", ").append(s.tables.get(i).location);
        return "배식 완료 " + s.servedTotal + "/" + s.total + "명" + (skipped.length() == 0 ? "" : " (건너뛴 식탁: " + skipped + ")");
    }

    private static JSONObject resultJson(TableServingSession.Snapshot s) {
        try {
            JSONArray arr = new JSONArray();
            for (int i = 0; i < s.tables.size(); i++) {
                arr.put(new JSONObject().put("name", s.tables.get(i).location).put("count", s.tables.get(i).children)
                        .put("served", s.servedPerTable.get(i)).put("skipped", s.skipped.get(i)));
            }
            return new JSONObject().put("served_total", s.servedTotal).put("total", s.total).put("tables", arr);
        } catch (JSONException e) {
            return null;
        }
    }

    private JSONObject planJson() {
        try {
            JSONArray arr = new JSONArray();
            int total = 0;
            for (Map.Entry<String, Integer> e : picked.entrySet()) {
                arr.put(new JSONObject().put("name", e.getKey()).put("count", e.getValue()));
                total += e.getValue();
            }
            JSONObject d = new JSONObject().put("tables", arr).put("total", total);
            if (remote != null && remote.requestedCount != null) d.put("requested_count", remote.requestedCount);
            return d;
        } catch (JSONException e) {
            return null;
        }
    }

    private void robotSay(String text) {
        try {
            if (robot.isReady()) robot.speak(text);
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        robot.addListener(locationListener);   // 등록 직후 onReadyChanged가 한 번 와서 위치를 읽는다
        DeliveryBridge bridge = DeliveryBridge.get();
        if (bridge != null) bridge.setScreen(this);
        session.attach();
    }

    @Override
    protected void onStop() {
        // 확인 창에서 화면을 벗어나면 취소, 배식 중이면 detach가 멈춤 → render → result(failed)
        if (remote != null && !remoteStarted) cancelRemote("화면을 벗어나 취소");
        session.detach();
        DeliveryBridge bridge = DeliveryBridge.get();
        if (bridge != null) {
            bridge.setScreen(null);
            bridge.setLocalServing(false);
        }
        robot.removeListener(locationListener);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        super.onStop();
    }

    // ------------------------------------------------------------ 설정: 식탁 고르기

    private void loadLocations() {
        List<String> all;
        try {
            all = robot.isReady() ? robot.getLocations() : new ArrayList<>();
        } catch (RuntimeException e) {
            all = new ArrayList<>();
        }
        locations.clear();
        hasHome = false;
        for (String s : all) {
            if (s == null || s.trim().isEmpty()) continue;
            if (s.trim().equalsIgnoreCase(HOME)) hasHome = true;
            else locations.add(s.trim());
        }
        java.util.Collections.sort(locations);
        if (!restored && !locations.isEmpty()) {
            restorePlan();
            restored = true;
        }
        // 지워진 위치는 고른 목록에서도 뺀다
        picked.keySet().retainAll(locations);
        checkReturn.setEnabled(hasHome);
        if (!hasHome) checkReturn.setChecked(false);
        renderLocations();
    }

    private void renderLocations() {
        locationList.removeAllViews();
        if (locations.isEmpty()) {
            TextView empty = text(robot.isReady() ? getString(R.string.table_no_locations) : "temi 연결을 기다리는 중…",
                    20, R.color.ink_soft, false);
            empty.setPadding(0, dp(24), 0, 0);
            locationList.addView(empty);
        }
        List<String> order = new ArrayList<>(picked.keySet());
        for (String loc : locations) {
            boolean on = picked.containsKey(loc);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(6), dp(12), dp(6));
            row.setBackgroundResource(R.drawable.bg_top_button);
            row.setClickable(true);
            row.setOnClickListener(v -> toggle(loc));

            TextView badge = text(on ? String.valueOf(order.indexOf(loc) + 1) : "○", 26,
                    on ? R.color.brand : R.color.ink_soft, true);
            badge.setGravity(Gravity.CENTER);
            row.addView(badge, new LinearLayout.LayoutParams(dp(56), LinearLayout.LayoutParams.WRAP_CONTENT));

            TextView name = text(loc, 24, R.color.ink, on);
            row.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

            if (on) {
                int n = picked.get(loc);
                row.addView(stepButton("−", () -> setCount(loc, n - 1)));
                TextView count = text(n + "명", 26, R.color.ink, true);
                count.setGravity(Gravity.CENTER);
                row.addView(count, new LinearLayout.LayoutParams(dp(96), LinearLayout.LayoutParams.WRAP_CONTENT));
                row.addView(stepButton("+", () -> setCount(loc, n + 1)));
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(76));
            lp.bottomMargin = dp(10);
            locationList.addView(row, lp);
        }
        renderSummary();
    }

    private void toggle(String loc) {
        if (remote != null && remoteStarted) return;
        if (picked.containsKey(loc)) picked.remove(loc);
        else picked.put(loc, DEFAULT_PER_TABLE);
        savePlan();
        renderLocations();
    }

    private void setCount(String loc, int n) {
        picked.put(loc, Math.max(TableServingSession.MIN_PER_TABLE, Math.min(TableServingSession.MAX_PER_TABLE, n)));
        savePlan();
        renderLocations();
    }

    private void renderSummary() {
        int total = 0;
        for (int n : picked.values()) total += n;
        planSummary.setText(picked.isEmpty() ? "식탁을 골라 주세요" : "식탁 " + picked.size() + "곳 · " + total + "명");
        StringBuilder route = new StringBuilder();
        for (String loc : picked.keySet()) route.append(route.length() == 0 ? "" : " → ").append(loc);
        if (!picked.isEmpty() && checkReturn.isChecked()) route.append(" → ").append(HOME);
        planRoute.setText(route);
        // 확인 모드: 선생님이 말한 총 인원과 식탁 합계가 다르면 강조
        boolean mismatch = remote != null && !remoteStarted && remote.requestedCount != null
                && remote.requestedCount != total;
        confirmMismatch.setVisibility(mismatch ? View.VISIBLE : View.GONE);
        if (mismatch) confirmMismatch.setText("말씀하신 인원 " + remote.requestedCount + "명 · 식탁 합계 " + total
                + "명 — −/+로 맞춰 주세요");
    }

    private void startRoute() {
        List<TableServingSession.Table> plan = new ArrayList<>();
        for (Map.Entry<String, Integer> e : picked.entrySet())
            plan.add(new TableServingSession.Table(e.getKey(), e.getValue()));
        session.start(plan, checkReturn.isChecked() && hasHome ? HOME : null, itemName);
    }

    // ------------------------------------------------------------ 설정 저장 (기기 안, 위치 이름·인원만)

    private void savePlan() {
        if (remote == null) TablePlanStore.save(this, picked, checkReturn.isChecked());   // 명령으로 채운 설정은 저장 안 함
        renderSummary();
    }

    private void restorePlan() {
        picked.clear();
        picked.putAll(TablePlanStore.load(this, locations));
        checkReturn.setChecked(TablePlanStore.returnHome(this));
    }

    // ------------------------------------------------------------ 순회 표시

    private TableServingSession.Snapshot lastSnapshot;

    private void render(TableServingSession.Snapshot s) {
        lastSnapshot = s;
        reportRemote(s);
        DeliveryBridge bridge = DeliveryBridge.get();
        if (bridge != null) bridge.setLocalServing(remote == null && s.isServing());
        boolean setup = s.phase == TableServingSession.Phase.SETUP;
        setupPanel.setVisibility(setup ? View.VISIBLE : View.GONE);
        servingPanel.setVisibility(setup ? View.GONE : View.VISIBLE);
        if (setup) {
            setupMessage.setText(TableServingSession.SETUP_MESSAGE.equals(s.message) ? "" : s.message);
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            return;
        }

        TableServingSession.Table t = s.current();
        boolean returning = s.phase == TableServingSession.Phase.RETURNING
                || (s.phase == TableServingSession.Phase.PAUSED && s.index >= s.tables.size());
        boolean finished = s.phase == TableServingSession.Phase.FINISHED;
        if (finished) tableName.setText("다 돌았어요! 🎉");
        else if (returning) tableName.setText(TableServingSession.ro(HOME) + " 돌아가는 중");
        else tableName.setText(t == null ? "" : t.location + " (" + (s.index + 1) + " / " + s.tables.size() + ")");
        tableProgress.setText(t == null || returning || finished ? ""
                : s.servedAtTable + " / " + t.children + "명 받았어요");
        overallProgress.setText("전체 " + s.servedTotal + " / " + s.total + "명");
        servingMessage.setText(s.message);
        servingMessage.setTextColor(ContextCompat.getColor(this,
                s.phase == TableServingSession.Phase.PAUSED || s.phase == TableServingSession.Phase.STOPPED
                        ? R.color.status_bad : R.color.ink_soft));

        boolean canThank = s.canThank();
        thankButton.setEnabled(canThank);
        thankButton.setAlpha(canThank ? 1f : 0.35f);
        thankButton.setText(s.phase == TableServingSession.Phase.MOVING ? "이동 중…" : getString(R.string.meal_thank));

        boolean ended = finished || s.phase == TableServingSession.Phase.STOPPED;
        nextButton.setVisibility(s.canSkip() ? View.VISIBLE : View.GONE);
        resumeButton.setVisibility(s.phase == TableServingSession.Phase.PAUSED ? View.VISIBLE : View.GONE);
        againButton.setVisibility(ended ? View.VISIBLE : View.GONE);
        stopButton.setVisibility(ended ? View.GONE : View.VISIBLE);

        if (s.isServing()) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    // ------------------------------------------------------------ 작은 도우미

    private TextView text(String s, int sp, int colorRes, boolean bold) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(ContextCompat.getColor(this, colorRes));
        if (bold) v.setTypeface(v.getTypeface(), Typeface.BOLD);
        return v;
    }

    private TextView stepButton(String label, Runnable onClick) {
        TextView b = text(label, 30, R.color.ink, true);
        b.setGravity(Gravity.CENTER);
        b.setBackgroundResource(R.drawable.bg_top_button);
        b.setClickable(true);
        b.setOnClickListener(v -> onClick.run());
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(60), dp(60)));
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
