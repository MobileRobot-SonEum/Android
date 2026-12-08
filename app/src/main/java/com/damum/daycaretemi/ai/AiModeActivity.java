package com.damum.daycaretemi.ai;

import android.content.Intent;
import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.damum.daycaretemi.R;
import com.damum.daycaretemi.ui.MenuGrid;
import com.damum.daycaretemi.ui.MenuItem;

import java.util.Arrays;
import java.util.List;

/**
 * AI 모드 선택 (메인화면의 "AI 모드"): 선생님 AI(PIN 잠금) / 친구 테미.
 * 아래 작은 버튼은 교사용 음성 인식 시험 화면.
 * <p>교사용·아이용은 서버의 같은 LLM 하나를 함께 쓴다 (서버 OLLAMA_NUM_PARALLEL로 동시 처리).
 */
public final class AiModeActivity extends AppCompatActivity {

    private static final int COLUMNS = 2;

    private List<MenuItem> modes() {
        return Arrays.asList(
                new MenuItem("👩", getString(R.string.ai_teacher), "말로 시키면 테미가 해요 · PIN",
                        ContextCompat.getColor(this, R.color.card_ai_teacher), TeacherAgentActivity.class),
                new MenuItem("😊", getString(R.string.ai_child), "테미랑 이야기해요",
                        ContextCompat.getColor(this, R.color.card_ai_child), ChildChatActivity.class)
        );
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_ai_mode);
        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        MenuGrid.render(this, findViewById(R.id.mode_grid), modes(), COLUMNS);
        findViewById(R.id.btn_asr_test).setOnClickListener(v -> startActivity(new Intent(this, AsrTestActivity.class)));
    }
}
