package com.damum.daycaretemi.ai;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.damum.daycaretemi.DaycareApp;
import com.damum.daycaretemi.R;
import com.damum.daycaretemi.robot.RobotController;
import com.damum.daycaretemi.server.AgentApi;
import com.damum.daycaretemi.server.AgentError;
import com.damum.daycaretemi.server.TeacherApi;
import com.damum.daycaretemi.server.TeacherConfig;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import okhttp3.Call;

/**
 * 선생님 AI (AI 모드 → 선생님 AI). PIN으로 잠그고, 교사가 쓴 지시를 서버 /agent/teacher로 보낸다.
 * <ul>
 *   <li>실행 단계를 한국어 목록으로 보이고({@link TeacherSteps}), 로봇 작업은 /robot/jobs/{id}로 1초마다 갱신</li>
 *   <li>needs_teacher면 질문을 보이고 같은 입력란에서 답한다 (session_id로 이어 감, 10분)</li>
 *   <li>멈춤 버튼은 잠금과 상관없이 항상 보인다: temi를 바로 멈추고(로컬) 서버 /robot/stop으로 남은 명령도 비운다</li>
 *   <li>시간 초과·네트워크 오류면 "다시 시도"</li>
 *   <li>부모님 메시지 초안은 내용 없이 "교사 앱 승인 대기"만 보인다 (승인은 교사 앱 전용)</li>
 * </ul>
 * 화면을 떠나거나(onStop) 3분 동안 만지지 않으면 다시 잠근다. 지시·답변 원문은 로그에 남기지 않는다.
 * <p><b>음성 입력:</b> 큰 마이크 버튼 → temi가 안내(되묻기 중이면 그 질문)를 말하고 듣는다({@link VoiceInput}).
 * 인식된 문장을 보여 주고 2초 뒤 자동으로 보낸다. 그 사이 '취소'·'다시 말하기'. 키보드 입력은 '키보드로 입력' 뒤에.
 * 로봇 작업이 끝나면 답변 아래에 "놀이방 도착" 같은 결과 한 줄({@link TeacherSteps#resultLine}).
 */
public final class TeacherAgentActivity extends AppCompatActivity {

    /** 추천 지시 (서버 도구로 할 수 있는 일). 장소 이름은 서버 locations.json·temi 저장 위치와 맞출 것 */
    private static final String[] SUGGESTIONS = {
            "식탁으로 가서 간식 시간이라고 말해 줘",
            "모두 자리에 앉아 달라고 말해 줘",
            "갈 수 있는 장소를 알려 줘",
            "오늘 있었던 일 기록을 정리해 줘",
    };

    private static final long RELOCK_IDLE_MS = 3 * 60_000;
    private static final long POLL_MS = 1_000;
    /** 로봇 작업 조회 상한 (배식은 선생님 확인·여러 식탁으로 길어짐) */
    private static final long POLL_LIMIT_MS = 20 * 60_000;
    private static final int MAX_PIN_FAILS = 5;
    private static final long PIN_LOCKOUT_MS = 30_000;
    private static final int AUTO_SEND_SECONDS = 2;
    private static final String LISTEN_PROMPT = "말씀해 주세요";

    private final Handler main = new Handler(Looper.getMainLooper());
    private RobotController robot;
    private TeacherApi api;
    private RobotBusyWatcher busyWatcher;

    private View lockPanel, contentPanel;
    private EditText pinInput, instructionInput;
    private TextView pinMessage, busyChip, stateText, idleText, answerText, questionText;
    private TextView btnSend, btnNewInstruction, btnRetry, inputLabel;
    private LinearLayout stepList;
    private ScrollView progressScroll;
    private TextView btnMic, voiceStatus, heardText, heardCountdown, btnKeyboard, resultLines;
    private View heardBox, keyboardPanel;
    private VoiceInput voice;
    /** 인식(또는 추천 지시)된 문장: 자동 전송 대기 중 */
    private String heard;
    private int countdown;
    private String lastQuestion;
    private final Runnable autoSendTick = new Runnable() {
        @Override
        public void run() {
            if (heard == null) return;
            if (countdown <= 0) {
                String t = heard;
                clearHeard();
                send(t, pendingSessionId);
                return;
            }
            heardCountdown.setText(countdown + "초 뒤에 보내요");
            countdown--;
            main.postDelayed(this, 1000);
        }
    };

    private boolean unlocked;
    private int pinFails;
    private long pinLockedUntil;

    private Call inFlight;
    /** 지금 답을 기다리는 되묻기의 session_id (없으면 새 지시 모드) */
    private String pendingSessionId;
    /** 다시 시도용: 마지막으로 보낸 요청 */
    private String lastText, lastSessionId;
    private final List<TeacherStep> steps = new ArrayList<>();
    private final Set<String> polling = new HashSet<>();
    private long repliedAt;
    private boolean started;

    private final Runnable relock = this::lock;
    private final VoiceTakeoverGuard takeoverGuard = new VoiceTakeoverGuard();
    private final Runnable pollJobs = new Runnable() {
        @Override
        public void run() {
            pollOnce();
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_teacher_agent);
        robot = DaycareApp.robot(this);
        api = new TeacherApi(this);
        busyWatcher = new RobotBusyWatcher(robot, DaycareApp.channel(this), this::showBusy);

        lockPanel = findViewById(R.id.lock_panel);
        contentPanel = findViewById(R.id.content_panel);
        pinInput = findViewById(R.id.pin_input);
        pinMessage = findViewById(R.id.pin_message);
        busyChip = findViewById(R.id.busy_chip);
        stateText = findViewById(R.id.state_text);
        idleText = findViewById(R.id.idle_text);
        answerText = findViewById(R.id.answer_text);
        questionText = findViewById(R.id.question_text);
        instructionInput = findViewById(R.id.instruction_input);
        inputLabel = findViewById(R.id.input_label);
        btnSend = findViewById(R.id.btn_send);
        btnNewInstruction = findViewById(R.id.btn_new_instruction);
        btnRetry = findViewById(R.id.btn_retry);
        stepList = findViewById(R.id.step_list);
        progressScroll = findViewById(R.id.progress_scroll);
        btnMic = findViewById(R.id.btn_mic);
        voiceStatus = findViewById(R.id.voice_status);
        heardBox = findViewById(R.id.heard_box);
        heardText = findViewById(R.id.heard_text);
        heardCountdown = findViewById(R.id.heard_countdown);
        btnKeyboard = findViewById(R.id.btn_keyboard);
        keyboardPanel = findViewById(R.id.keyboard_panel);
        resultLines = findViewById(R.id.result_lines);
        voice = new VoiceInput(robot, voiceCallback);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_stop).setOnClickListener(v -> stopRobot());
        findViewById(R.id.btn_unlock).setOnClickListener(v -> tryUnlock());
        pinInput.setOnEditorActionListener((v, actionId, e) -> {
            if (isSubmit(actionId, e)) {
                tryUnlock();
                return true;
            }
            return false;
        });
        btnSend.setOnClickListener(v -> send(instructionInput.getText().toString(), pendingSessionId));
        btnMic.setOnClickListener(v -> {
            if (voice.state() != VoiceInput.State.IDLE) {
                voice.cancel();
                voiceStatus.setText("");
            } else {
                startListening();
            }
        });
        findViewById(R.id.btn_heard_cancel).setOnClickListener(v -> {
            clearHeard();
            voiceStatus.setText("취소했어요");
        });
        findViewById(R.id.btn_heard_again).setOnClickListener(v -> {
            clearHeard();
            startListening();
        });
        btnKeyboard.setOnClickListener(v -> {
            boolean show = keyboardPanel.getVisibility() != View.VISIBLE;
            keyboardPanel.setVisibility(show ? View.VISIBLE : View.GONE);
            btnKeyboard.setText(show ? R.string.voice_keyboard_hide : R.string.voice_keyboard);
            if (!show) hideKeyboard(instructionInput);
        });
        btnNewInstruction.setOnClickListener(v -> {
            pendingSessionId = null;
            questionText.setVisibility(View.GONE);
            renderInputMode();
        });
        btnRetry.setOnClickListener(v -> {
            if (lastText != null) send(lastText, lastSessionId);
        });
        buildSuggestions();

        String pinProblem = TeacherConfig.pinProblem();
        if (pinProblem != null) {
            pinMessage.setText(pinProblem);
            pinInput.setEnabled(false);
            findViewById(R.id.btn_unlock).setEnabled(false);
        }
        renderLock();
        renderInputMode();
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        busyWatcher.attach();
        voice.attach();
        main.post(pollJobs);
    }

    @Override
    protected void onStop() {
        started = false;
        busyWatcher.detach();
        voice.detach();
        main.removeCallbacks(pollJobs);
        if (unlocked && takeoverGuard.reclaimIfTakenOver(this)) {
            // temi 런처가 음성 인식 직후 화면을 가림 → 잠그지 않고, 들은 문장·자동 전송도 그대로 두고 돌아온다
            super.onStop();
            return;
        }
        clearHeard();
        lock();   // 다른 화면으로 가거나 화면이 꺼지면 다시 잠금
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (inFlight != null) inFlight.cancel();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public void onUserInteraction() {
        super.onUserInteraction();
        if (unlocked) {
            main.removeCallbacks(relock);
            main.postDelayed(relock, RELOCK_IDLE_MS);
        }
    }

    // ------------------------------------------------------------ 잠금

    private void tryUnlock() {
        long now = SystemClock.elapsedRealtime();
        if (now < pinLockedUntil) {
            pinMessage.setText("잠시 뒤에 다시 시도하세요 (" + ((pinLockedUntil - now) / 1000 + 1) + "초)");
            return;
        }
        String entered = pinInput.getText().toString();
        pinInput.setText("");
        if (TeacherConfig.checkPin(entered)) {
            pinFails = 0;
            pinMessage.setText("");
            unlocked = true;
            hideKeyboard(pinInput);
            renderLock();
            onUserInteraction();   // 자동 잠금 타이머 시작
            String problem = TeacherConfig.problem();
            if (problem != null) setState(problem, R.color.status_bad);
            return;
        }
        pinFails++;
        if (pinFails >= MAX_PIN_FAILS) {
            pinFails = 0;
            pinLockedUntil = now + PIN_LOCKOUT_MS;
            pinMessage.setText("PIN이 " + MAX_PIN_FAILS + "번 틀렸어요. 30초 뒤에 다시 시도하세요.");
        } else {
            pinMessage.setText("PIN이 틀렸어요. (" + pinFails + "/" + MAX_PIN_FAILS + ")");
        }
    }

    private void lock() {
        if (!unlocked) return;
        unlocked = false;
        main.removeCallbacks(relock);
        voice.cancel();
        clearHeard();
        hideKeyboard(instructionInput);
        renderLock();
    }

    private void renderLock() {
        lockPanel.setVisibility(unlocked ? View.GONE : View.VISIBLE);
        contentPanel.setVisibility(unlocked ? View.VISIBLE : View.GONE);
    }

    // ------------------------------------------------------------ 지시 보내기

    private void buildSuggestions() {
        LinearLayout list = findViewById(R.id.suggestion_list);
        for (String s : SUGGESTIONS) {
            TextView chip = new TextView(this);
            chip.setText(s);
            chip.setTextColor(ContextCompat.getColor(this, R.color.ink));
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            chip.setBackgroundResource(R.drawable.bg_top_button);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            int pad = dp(20);
            chip.setPadding(pad, dp(14), pad, dp(14));
            chip.setClickable(true);
            chip.setFocusable(true);
            chip.setOnClickListener(v -> {
                // 되묻기 중이면 답이 아니라 새 지시로 보낸다. 음성과 같이 2초 뒤 자동 전송(그 사이 취소 가능)
                pendingSessionId = null;
                questionText.setVisibility(View.GONE);
                renderInputMode();
                voice.cancel();
                showHeard(s);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(10);
            list.addView(chip, lp);
        }
    }

    private void send(String text, String sessionId) {
        if (!unlocked) return;
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) {
            setState(sessionId != null ? "답을 입력해 주세요." : "지시를 입력해 주세요.", R.color.status_wait);
            return;
        }
        if (inFlight != null) inFlight.cancel();
        voice.cancel();
        clearHeard();
        lastText = t;
        lastSessionId = sessionId;
        pendingSessionId = null;
        hideKeyboard(instructionInput);
        instructionInput.setText("");
        btnRetry.setVisibility(View.GONE);
        questionText.setVisibility(View.GONE);
        answerText.setVisibility(View.GONE);
        if (sessionId == null) {
            // 새 지시: 앞 단계 목록을 지운다. 이어 가기면 앞 단계 아래에 덧붙인다
            steps.clear();
            polling.clear();
            stepList.removeAllViews();
            resultLines.setText("");
            resultLines.setVisibility(View.GONE);
        }
        idleText.setVisibility(View.GONE);
        setSending(true);
        setState(sessionId != null ? "답을 받아 이어서 하는 중… (최대 1분)" : "생각 중… (최대 1분)", R.color.status_wait);
        renderInputMode();

        inFlight = api.instruct(t, sessionId, new AgentApi.ResultCallback<TeacherApi.Reply>() {
            @Override
            public void onSuccess(TeacherApi.Reply r) {
                inFlight = null;
                setSending(false);
                showReply(r);
            }

            @Override
            public void onError(AgentError e) {
                inFlight = null;
                setSending(false);
                setState(TeacherApi.message(e), R.color.status_bad);
                boolean retryable = e.kind == AgentError.Kind.TIMEOUT || e.kind == AgentError.Kind.SERVER
                        || e.kind == AgentError.Kind.NETWORK || e.kind == AgentError.Kind.DNS;
                btnRetry.setVisibility(retryable ? View.VISIBLE : View.GONE);
                if (e.httpCode == 404) {   // 이어 갈 대화가 사라짐 → 새 지시 모드
                    pendingSessionId = null;
                    renderInputMode();
                }
            }
        });
    }

    private void showReply(TeacherApi.Reply r) {
        repliedAt = SystemClock.elapsedRealtime();
        steps.addAll(r.steps);
        renderSteps();

        if (r.needsTeacher()) {
            pendingSessionId = r.sessionId;
            String q = r.question != null ? r.question : r.answer;
            lastQuestion = q;
            questionText.setText("❓ " + q + (r.sessionId == null ? "\n\n(이어 가기를 쓸 수 없어요. 새 지시로 보내 주세요.)" : ""));
            questionText.setVisibility(View.VISIBLE);
            setState("선생님 답을 기다려요", R.color.status_wait);
        } else {
            pendingSessionId = null;
            answerText.setText(r.answer);
            answerText.setBackgroundResource(r.emergencyRedirect ? R.drawable.bg_emergency : 0);
            answerText.setVisibility(r.answer.isEmpty() ? View.GONE : View.VISIBLE);
            if (r.stopped) {
                // 멈춤 버튼(또는 교사 앱 정지)으로 멈춘 지시: 다시 시도는 보이지 않는다 (일부러 멈춘 것)
                setState("정지됨 — 남은 동작은 하지 않았어요", R.color.status_wait);
            } else if (r.failed()) {
                setState(r.timedOut ? "시간 초과" : "실패", R.color.status_bad);
                btnRetry.setVisibility(r.timedOut ? View.VISIBLE : View.GONE);
            } else if (r.emergencyRedirect) {
                setState("응급 안내", R.color.status_bad);
            } else {
                setState("완료", R.color.status_ok);
            }
        }
        renderInputMode();
        progressScroll.post(() -> progressScroll.fullScroll(View.FOCUS_DOWN));
        main.removeCallbacks(pollJobs);
        main.post(pollJobs);
    }

    private void renderInputMode() {
        boolean answering = pendingSessionId != null;
        inputLabel.setText(answering ? "질문에 답하기" : getString(R.string.teacher_input_label));
        instructionInput.setHint(answering ? R.string.teacher_answer_hint : R.string.teacher_input_hint);
        btnSend.setText(answering ? R.string.teacher_answer_send : R.string.teacher_send);
        btnNewInstruction.setVisibility(answering ? View.VISIBLE : View.GONE);
    }

    private void setSending(boolean sending) {
        btnSend.setEnabled(!sending);
        btnSend.setAlpha(sending ? 0.5f : 1f);
        btnMic.setEnabled(!sending);
        btnMic.setAlpha(sending ? 0.5f : 1f);
    }

    // ------------------------------------------------------------ 음성 입력

    private final VoiceInput.Callback voiceCallback = new VoiceInput.Callback() {
        @Override
        public void onVoiceState(VoiceInput.State st) {
            switch (st) {
                case LISTENING:
                    takeoverGuard.mark();
                    btnMic.setText(R.string.voice_mic_listening);
                    voiceStatus.setText("🎤 듣는 중…");
                    break;
                case RECOGNIZING:
                    voiceStatus.setText("알아듣는 중…");
                    break;
                default:
                    btnMic.setText(R.string.voice_mic);
            }
        }

        @Override
        public void onVoiceResult(String text) {
            takeoverGuard.mark();
            if (!unlocked) return;
            voiceStatus.setText("");
            showHeard(text);
        }

        @Override
        public void onVoiceFailed(String reason) {
            voiceStatus.setText(reason + " — 마이크를 다시 눌러 주세요");
        }
    };

    private void startListening() {
        if (!unlocked || inFlight != null) return;
        clearHeard();
        // 되묻기 중이면 temi가 질문을 읽어 주고 답을 듣는다
        String prompt = pendingSessionId != null && lastQuestion != null
                ? TeacherSteps.shorten(lastQuestion, 120) : LISTEN_PROMPT;
        voice.listen(prompt);
    }

    /** 인식된 문장을 보이고 2초 뒤 자동 전송 */
    private void showHeard(String text) {
        main.removeCallbacks(autoSendTick);
        heard = text;
        heardText.setText("“" + text + "”");
        heardBox.setVisibility(View.VISIBLE);
        countdown = AUTO_SEND_SECONDS;
        autoSendTick.run();
    }

    private void clearHeard() {
        main.removeCallbacks(autoSendTick);
        heard = null;
        if (heardBox != null) heardBox.setVisibility(View.GONE);
    }

    /** 끝난 로봇 작업마다 결과 한 줄 ("놀이방 도착") */
    private void renderResultLines() {
        StringBuilder sb = new StringBuilder();
        for (TeacherStep s : steps) {
            String line = TeacherSteps.resultLine(s);
            if (line == null) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(TeacherSteps.tone(s) == TeacherSteps.Tone.OK ? "✓ " : "✗ ").append(line);
        }
        resultLines.setText(sb);
        resultLines.setVisibility(sb.length() == 0 ? View.GONE : View.VISIBLE);
        int color = sb.indexOf("✗") >= 0 ? R.color.status_bad : R.color.status_ok;
        resultLines.setTextColor(ContextCompat.getColor(this, color));
    }

    // ------------------------------------------------------------ 단계 표시 · 로봇 작업 상태

    private void renderSteps() {
        stepList.removeAllViews();
        for (int i = 0; i < steps.size(); i++) {
            TeacherStep s = steps.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));

            TextView what = new TextView(this);
            what.setText((i + 1) + ". " + TeacherSteps.describe(s));
            what.setTextColor(ContextCompat.getColor(this, R.color.ink));
            what.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
            row.addView(what, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));

            TextView status = new TextView(this);
            status.setText(TeacherSteps.status(s));
            status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            status.setTypeface(status.getTypeface(), android.graphics.Typeface.BOLD);
            status.setGravity(Gravity.END);
            status.setTextColor(ContextCompat.getColor(this, toneColor(TeacherSteps.tone(s))));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = dp(16);
            row.addView(status, lp);
            stepList.addView(row);
        }
    }

    private static int toneColor(TeacherSteps.Tone tone) {
        switch (tone) {
            case OK: return R.color.status_ok;
            case BAD: return R.color.status_bad;
            default: return R.color.status_wait;
        }
    }

    /** 끝나지 않은 로봇 작업을 1초마다 조회 (응답 뒤 최대 5분) */
    private void pollOnce() {
        if (!started) return;
        boolean waiting = false;
        boolean withinLimit = SystemClock.elapsedRealtime() - repliedAt < POLL_LIMIT_MS;
        for (TeacherStep s : steps) {
            if (!s.waitingForJob()) continue;
            waiting = true;
            if (!withinLimit || polling.contains(s.jobId)) continue;
            polling.add(s.jobId);
            api.job(s.jobId, new AgentApi.ResultCallback<TeacherApi.Job>() {
                @Override
                public void onSuccess(TeacherApi.Job job) {
                    polling.remove(s.jobId);
                    String before = s.jobStatus + "|" + s.progressStatus + "|" + s.progressIndex + "|" + s.servedTotal;
                    s.jobStatus = job.status;
                    s.jobMessage = job.message;
                    s.progressStatus = job.progressStatus;
                    s.progressIndex = job.progressIndex;
                    s.progressTables = job.progressTables;
                    s.servedTotal = job.servedTotal;
                    s.totalCount = job.totalCount;
                    s.skippedTables = job.skippedTables;
                    String after = s.jobStatus + "|" + s.progressStatus + "|" + s.progressIndex + "|" + s.servedTotal;
                    if (before.equals(after)) return;
                    renderSteps();
                    renderResultLines();
                }

                @Override
                public void onError(AgentError e) {
                    polling.remove(s.jobId);   // 다음 주기에 다시
                }
            });
        }
        if (waiting && withinLimit) main.postDelayed(pollJobs, POLL_MS);
    }

    // ------------------------------------------------------------ 정지 · 이동 중

    /**
     * 로컬에서 바로 멈추고, 서버에도 정지를 보낸다. PIN 없이도 동작.
     * 서버는 정지 번호를 올려 진행 중인 선생님 AI 지시를 취소하고(응답 stopped=true), 남은 명령 큐도 비운다.
     */
    private void stopRobot() {
        robot.stopApproach();
        robot.stopMovement();
        robot.cancelSpeech();
        Toast.makeText(this, "멈췄어요", Toast.LENGTH_SHORT).show();
        if (TeacherConfig.problem() != null) return;   // 서버 설정이 없으면 로컬 정지만
        api.stop(new AgentApi.ResultCallback<Boolean>() {
            @Override
            public void onSuccess(Boolean allAcked) {
                if (!allAcked) Toast.makeText(TeacherAgentActivity.this,
                        "서버 정지 명령에 temi가 답하지 않았어요. 화면에서 확인해 주세요.", Toast.LENGTH_LONG).show();
            }

            @Override
            public void onError(AgentError e) {
                // 로컬 정지는 이미 했음. 서버에 남은 명령이 있을 수 있음을 알린다
                if (e.httpCode != 409) Toast.makeText(TeacherAgentActivity.this,
                        "서버 정지 실패: " + TeacherApi.message(e), Toast.LENGTH_LONG).show();
            }
        });
    }

    private void showBusy(String label) {
        busyChip.setText(label == null ? "" : "🚶 " + label);
        busyChip.setVisibility(label == null ? View.GONE : View.VISIBLE);
    }

    // ------------------------------------------------------------ 기타

    private void setState(String text, int colorRes) {
        stateText.setText(text);
        stateText.setTextColor(ContextCompat.getColor(this, colorRes));
    }

    /** 키보드의 완료 버튼 또는 Enter 키 (temi 키보드·하드웨어 Enter는 actionId가 IME_NULL로 온다) */
    static boolean isSubmit(int actionId, KeyEvent e) {
        if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_SEND) return true;
        return e != null && e.getKeyCode() == KeyEvent.KEYCODE_ENTER && e.getAction() == KeyEvent.ACTION_DOWN;
    }

    private void hideKeyboard(View v) {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
