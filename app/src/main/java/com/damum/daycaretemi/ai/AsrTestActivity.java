package com.damum.daycaretemi.ai;

import android.os.Bundle;
import android.util.TypedValue;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.damum.daycaretemi.DaycareApp;
import com.damum.daycaretemi.R;
import com.damum.daycaretemi.robot.RobotController;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 음성 인식 시험 (교사용, AI 모드 화면 아래 버튼). {@link RobotController#askQuestion} → onAsrResult로
 * temi가 한국어를 인식하는지만 확인한다. 아이 대화·응급 해제("테미, 괜찮아")에 붙이는 것은 다음 단계.
 * <p>인식 결과는 이 화면에만 보이고 로그·파일에 남기지 않는다. 화면을 떠나면 사라진다.
 */
public final class AsrTestActivity extends AppCompatActivity {

    private static final String PROMPT = "말씀해 주세요";

    private RobotController robot;
    private TextView status;
    private LinearLayout results;
    private boolean ready;
    private int count;

    private final RobotController.Listener listener = new RobotController.Listener() {
        @Override
        public void onReadyChanged(boolean r) {
            ready = r;
            if (!r) status.setText("temi 연결 대기 중");
            else if (count == 0) status.setText("준비됨");
        }

        @Override
        public void onConversationStatus(RobotController.ConversationStatus s) {
            switch (s) {
                case LISTENING: status.setText("🎤 듣는 중…"); break;
                case THINKING: status.setText("인식 중…"); break;
                case SPEAKING: status.setText("temi가 말하는 중"); break;
                default: status.setText("대기");
            }
        }

        @Override
        public void onAsrResult(String text) {
            addResult(text);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_asr_test);
        robot = DaycareApp.robot(this);
        status = findViewById(R.id.asr_status);
        results = findViewById(R.id.result_list);
        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        findViewById(R.id.btn_listen).setOnClickListener(v -> {
            if (!ready) {
                status.setText("temi가 아직 연결되지 않았어요");
                return;
            }
            status.setText("시작…");
            robot.askQuestion(PROMPT);
        });
        findViewById(R.id.btn_finish).setOnClickListener(v -> robot.finishConversation());
    }

    @Override
    protected void onStart() {
        super.onStart();
        robot.addListener(listener);
    }

    @Override
    protected void onStop() {
        robot.finishConversation();
        robot.removeListener(listener);
        super.onStop();
    }

    private void addResult(String text) {
        count++;
        String t = text == null ? "" : text;
        String time = new SimpleDateFormat("HH:mm:ss", Locale.KOREA).format(new Date());
        boolean korean = hasHangul(t);
        String head = count + ")  " + time + "  ·  " + t.length() + "자  ·  "
                + (t.isEmpty() ? "빈 결과" : korean ? "한국어 ✓" : "한국어 아님");

        TextView meta = new TextView(this);
        meta.setText(head);
        meta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        meta.setTextColor(ContextCompat.getColor(this, korean ? R.color.status_ok : R.color.status_bad));
        TextView body = new TextView(this);
        body.setText(t.isEmpty() ? "(없음)" : t);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        body.setTextColor(ContextCompat.getColor(this, R.color.ink));
        int pad = Math.round(14 * getResources().getDisplayMetrics().density);
        body.setPadding(0, 0, 0, pad);

        results.addView(body, 0);   // 최신이 위
        results.addView(meta, 0);
        status.setText("인식됨");
    }

    /** 한글 음절·자모가 하나라도 있으면 true */
    static boolean hasHangul(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 0xAC00 && c <= 0xD7A3) || (c >= 0x1100 && c <= 0x11FF) || (c >= 0x3130 && c <= 0x318F)) return true;
        }
        return false;
    }
}
