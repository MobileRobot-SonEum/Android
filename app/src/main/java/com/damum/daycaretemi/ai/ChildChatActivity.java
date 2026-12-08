package com.damum.daycaretemi.ai;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.damum.daycaretemi.DaycareApp;
import com.damum.daycaretemi.R;
import com.damum.daycaretemi.robot.RobotController;
import com.damum.daycaretemi.server.AgentApi;
import com.damum.daycaretemi.server.AgentError;
import com.damum.daycaretemi.server.ServerConfig;

import okhttp3.Call;

/**
 * 친구 테미 (AI 모드 → 친구 테미, 아이용). 아이가 쓴 말을 /agent/child로 보내고 답을 크게 보이며 temi가 읽는다.
 * <ul>
 *   <li>기다리는 동안 "생각 중…"과 생각하는 얼굴</li>
 *   <li>alert(위험 신호)가 와도 아이 화면에는 경고 없이 답만 — 교사 알림은 서버가 보낸다</li>
 *   <li>서버 실패: 5xx·네트워크 오류는 1초 뒤 1번만 다시 보내고, 그래도 안 되면 대체 답변(temi_api.md)</li>
 *   <li>새 말을 보내면 앞 요청은 취소하고 새 말만 처리</li>
 * </ul>
 * <b>음성 입력:</b> 큰 마이크 버튼 → temi가 "응, 말해 봐!" 하고 듣는다({@link VoiceInput}). 인식되면 바로 보낸다.
 * 무음·인식 실패면 "다시 말해 줄래?"라고 말하고 한 번 더 듣는다. 키보드 입력은 '키보드로 입력' 뒤에.
 * 아이 말·답변 원문은 로그에 남기지 않는다(AgentApi·VoiceInput이 글자 수만 남김).
 */
public final class ChildChatActivity extends AppCompatActivity {

    private static final String[] SUGGESTIONS = {
            "사과는 영어로 뭐야?",
            "공룡 이야기 해 줘",
            "수수께끼 내 줘",
            "오늘 기분이 좋아!",
    };
    private static final long RETRY_DELAY_MS = 1_000;
    private static final long DOTS_MS = 400;
    private static final String LISTEN_PROMPT = "응, 말해 봐!";
    private static final String RETRY_PROMPT = "다시 말해 줄래?";

    private final Handler main = new Handler(Looper.getMainLooper());
    private RobotController robot;
    private AgentApi api;
    private RobotBusyWatcher busyWatcher;

    private TemiFaceView face;
    private TextView childText, replyText, busyChip, footnote, btnSend;
    private EditText input;
    private TextView btnMic, btnKeyboard;
    private View inputRow;
    private VoiceInput voice;
    private boolean voiceRetried;   // 무음·실패 뒤 "다시 말해 줄래?" 한 번 했는지

    private Call inFlight;
    private Runnable pendingRetry;
    private int requestSeq;          // 늦게 온 앞 요청의 응답을 버리는 데 사용
    private String speaking;         // temi가 읽고 있는 답변 (speech 이벤트 짝 맞추기)
    private int dots;

    private final Runnable thinkingDots = new Runnable() {
        @Override
        public void run() {
            dots = (dots + 1) % 4;
            StringBuilder sb = new StringBuilder(getString(R.string.child_thinking));
            for (int i = 0; i < dots; i++) sb.append('.');
            replyText.setText(sb);
            main.postDelayed(this, DOTS_MS);
        }
    };

    private final Runnable faceIdle = () -> face.setMood(TemiFaceView.Mood.IDLE);

    private final RobotController.Listener speechListener = new RobotController.Listener() {
        @Override
        public void onSpeechStatus(String text, RobotController.SpeechStatus status) {
            if (speaking == null || !speaking.equals(text)) return;
            if (status == RobotController.SpeechStatus.STARTED) {
                face.setMood(TemiFaceView.Mood.SPEAKING);
            } else {
                speaking = null;
                face.setMood(TemiFaceView.Mood.IDLE);
            }
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_child_chat);
        robot = DaycareApp.robot(this);
        api = new AgentApi(this);
        busyWatcher = new RobotBusyWatcher(robot, DaycareApp.channel(this), this::showBusy);

        face = findViewById(R.id.face);
        childText = findViewById(R.id.child_text);
        replyText = findViewById(R.id.reply_text);
        busyChip = findViewById(R.id.busy_chip);
        footnote = findViewById(R.id.footnote);
        input = findViewById(R.id.child_input);
        btnSend = findViewById(R.id.btn_send);
        btnMic = findViewById(R.id.btn_mic);
        btnKeyboard = findViewById(R.id.btn_keyboard);
        inputRow = findViewById(R.id.input_row);
        voice = new VoiceInput(robot, voiceCallback);
        btnMic.setOnClickListener(v -> {
            if (voice.state() != VoiceInput.State.IDLE) {
                voice.cancel();
                return;
            }
            if (speaking != null) robot.cancelSpeech();
            speaking = null;
            voiceRetried = false;
            voice.listen(LISTEN_PROMPT);
        });
        btnKeyboard.setOnClickListener(v -> {
            boolean show = inputRow.getVisibility() != View.VISIBLE;
            inputRow.setVisibility(show ? View.VISIBLE : View.GONE);
            btnKeyboard.setText(show ? R.string.voice_keyboard_hide : R.string.voice_keyboard);
            if (!show) hideKeyboard();
        });

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        btnSend.setOnClickListener(v -> sendFromInput());
        input.setOnEditorActionListener((v, actionId, e) -> {
            if (TeacherAgentActivity.isSubmit(actionId, e)) {
                sendFromInput();
                return true;
            }
            return false;
        });
        buildSuggestions();
        String problem = ServerConfig.problem();
        if (problem != null) footnote.setText("설정 필요: " + problem);
    }

    @Override
    protected void onStart() {
        super.onStart();
        busyWatcher.attach();
        robot.addListener(speechListener);
        voice.attach();
    }

    @Override
    protected void onStop() {
        busyWatcher.detach();
        robot.removeListener(speechListener);
        voice.detach();
        if (takeoverGuard.reclaimIfTakenOver(this)) {
            // temi 런처가 음성 인식 직후 화면을 가림 → 보낸 말은 취소하지 않고 화면만 다시 앞으로
            super.onStop();
            return;
        }
        cancelRequest();
        stopThinking();
        if (speaking != null) robot.cancelSpeech();
        speaking = null;
        face.setMood(TemiFaceView.Mood.IDLE);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void buildSuggestions() {
        LinearLayout row = findViewById(R.id.suggestion_row);
        for (int i = 0; i < SUGGESTIONS.length; i++) {
            String s = SUGGESTIONS[i];
            TextView chip = new TextView(this);
            chip.setText(s);
            chip.setTextColor(ContextCompat.getColor(this, R.color.ink));
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
            chip.setBackgroundResource(R.drawable.bg_top_button);
            chip.setGravity(Gravity.CENTER);
            chip.setMaxLines(1);
            chip.setPadding(dp(12), dp(16), dp(12), dp(16));
            chip.setClickable(true);
            chip.setFocusable(true);
            chip.setOnClickListener(v -> send(s));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
            if (i > 0) lp.leftMargin = dp(12);
            row.addView(chip, lp);
        }
    }

    private void sendFromInput() {
        String t = input.getText().toString().trim();
        if (t.isEmpty()) return;
        input.setText("");
        hideKeyboard();
        send(t);
    }

    private void send(String text) {
        voice.cancel();
        cancelRequest();
        if (speaking != null) robot.cancelSpeech();
        speaking = null;
        main.removeCallbacks(faceIdle);
        int seq = ++requestSeq;
        childText.setText("나: " + text);
        childText.setVisibility(View.VISIBLE);
        face.setMood(TemiFaceView.Mood.THINKING);
        startThinking();
        request(text, seq, false);
    }

    private void request(String text, int seq, boolean retried) {
        inFlight = api.childTalk(ServerConfig.DEVICE_ID_VALUE, text, new AgentApi.ResultCallback<AgentApi.ChildReply>() {
            @Override
            public void onSuccess(AgentApi.ChildReply r) {
                if (seq != requestSeq) return;
                inFlight = null;
                footnote.setText("");
                // alert_level이 있어도 아이 화면에는 표시하지 않는다 (서버가 교사에게 알림)
                answer(r.reply);
            }

            @Override
            public void onError(AgentError e) {
                if (seq != requestSeq) return;
                inFlight = null;
                boolean retryable = e.kind == AgentError.Kind.SERVER || e.kind == AgentError.Kind.NETWORK;
                if (retryable && !retried) {
                    pendingRetry = () -> {
                        pendingRetry = null;
                        if (seq == requestSeq) request(text, seq, true);
                    };
                    main.postDelayed(pendingRetry, RETRY_DELAY_MS);
                    return;
                }
                // 아이에게는 기술적인 말 대신 대체 답변. 설정·키 문제는 교사가 볼 수 있게 아래에 작게
                if (!e.shouldSpeakFallback()) footnote.setText(e.userMessage());
                answer(AgentApi.FALLBACK_REPLY);
            }
        });
    }

    private final VoiceTakeoverGuard takeoverGuard = new VoiceTakeoverGuard();

    private final VoiceInput.Callback voiceCallback = new VoiceInput.Callback() {
        @Override
        public void onVoiceState(VoiceInput.State st) {
            btnMic.setText(st == VoiceInput.State.IDLE ? getString(R.string.voice_mic)
                    : st == VoiceInput.State.RECOGNIZING ? "알아듣는 중…" : "🎤 듣는 중…");
        }

        @Override
        public void onVoiceResult(String text) {
            takeoverGuard.mark();
            voiceRetried = false;
            send(text);   // 인식되면 바로 보낸다
        }

        @Override
        public void onVoiceFailed(String reason) {
            if (!voiceRetried && robot.isReady()) {
                voiceRetried = true;
                voice.listen(RETRY_PROMPT);   // temi가 "다시 말해 줄래?"라고 말하고 한 번 더 듣는다
                return;
            }
            voiceRetried = false;
            replyText.setText("마이크를 누르고 다시 말해 줘!");
        }
    };

    private void answer(String reply) {
        stopThinking();
        replyText.setText(reply);
        if (robot.isReady()) {
            speaking = reply;
            robot.speak(reply);
            face.setMood(TemiFaceView.Mood.SPEAKING);
            // TTS 이벤트가 오지 않아도 얼굴이 계속 말하는 모양으로 남지 않게
            main.postDelayed(faceIdle, Math.max(4000, reply.length() * 300L));
        } else {
            // temi가 아니면(연결 전) 읽는 척만: 글자 수만큼 입을 움직인다
            face.setMood(TemiFaceView.Mood.SPEAKING);
            main.postDelayed(faceIdle, Math.max(1200, reply.length() * 120L));
        }
    }

    private void cancelRequest() {
        if (inFlight != null) inFlight.cancel();
        inFlight = null;
        if (pendingRetry != null) main.removeCallbacks(pendingRetry);
        pendingRetry = null;
    }

    private void startThinking() {
        main.removeCallbacks(thinkingDots);
        dots = 0;
        thinkingDots.run();
    }

    private void stopThinking() {
        main.removeCallbacks(thinkingDots);
    }

    private void showBusy(String label) {
        busyChip.setText(label == null ? "" : "🚶 " + label);
        busyChip.setVisibility(label == null ? View.GONE : View.VISIBLE);
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
