package com.damum.daycaretemi.meal;

import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.damum.daycaretemi.DaycareApp;
import com.damum.daycaretemi.FlavorModule;
import com.damum.daycaretemi.R;

/**
 * 배식 화면 (메인화면의 "배식"에서 진입).
 * 선생님이 바구니를 채우고 인원을 정해 "완료" → temi가 카메라로 아이를 찾아 다가가고,
 * 아이가 간식을 집고 "고마워!"를 누르면 다음 아이에게 간다. 인원수만큼 받으면 끝.
 * 진행 규칙은 {@link ServingSession}. 화면을 벗어나면 배식은 멈춘다.
 */
public class MealServingActivity extends AppCompatActivity {

    private static final String KEY_CHILDREN = "children";
    private static final int DEFAULT_CHILDREN = 5;

    private ServingSession session;
    private int children = DEFAULT_CHILDREN;

    private View setupPanel, servingPanel;
    private TextView childrenCount, setupMessage, progress, message;
    private TextView thankButton, resumeButton, againButton, stopButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_meal_serving);
        if (savedInstanceState != null) children = savedInstanceState.getInt(KEY_CHILDREN, DEFAULT_CHILDREN);

        setupPanel = findViewById(R.id.setup_panel);
        servingPanel = findViewById(R.id.serving_panel);
        childrenCount = findViewById(R.id.children_count);
        setupMessage = findViewById(R.id.setup_message);
        progress = findViewById(R.id.serving_progress);
        message = findViewById(R.id.serving_message);
        thankButton = findViewById(R.id.btn_thank);
        resumeButton = findViewById(R.id.btn_resume);
        againButton = findViewById(R.id.btn_again);
        stopButton = findViewById(R.id.btn_stop);

        session = new ServingSession(DaycareApp.robot(this), this::render);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());   // onStop에서 detach → 배식 중이면 멈춤
        findViewById(R.id.btn_minus).setOnClickListener(v -> setChildren(children - 1));
        findViewById(R.id.btn_plus).setOnClickListener(v -> setChildren(children + 1));
        findViewById(R.id.btn_done).setOnClickListener(v -> session.start(children));
        thankButton.setOnClickListener(v -> session.thankYou(SystemClock.uptimeMillis()));
        resumeButton.setOnClickListener(v -> session.resume());
        againButton.setOnClickListener(v -> session.reset());
        stopButton.setOnClickListener(v -> session.stopByTeacher());
        setChildren(children);
        FlavorModule.attachDevTools(this, findViewById(R.id.dev_container));
    }

    @Override
    protected void onStart() {
        super.onStart();
        session.attach();
    }

    @Override
    protected void onStop() {
        session.detach();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(KEY_CHILDREN, children);
    }

    private void setChildren(int n) {
        children = Math.max(ServingSession.MIN_CHILDREN, Math.min(ServingSession.MAX_CHILDREN, n));
        childrenCount.setText(getString(R.string.meal_children_value, children));
    }

    private void render(ServingSession.Snapshot s) {
        boolean setup = s.phase == ServingSession.Phase.SETUP;
        setupPanel.setVisibility(setup ? View.VISIBLE : View.GONE);
        servingPanel.setVisibility(setup ? View.GONE : View.VISIBLE);
        if (setup) {
            // 설정 화면에서는 문제가 있을 때만 메시지 (예: temi 연결 안 됨)
            setupMessage.setText(ServingSession.SETUP_MESSAGE.equals(s.message) ? "" : s.message);
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            return;
        }

        progress.setText(getString(R.string.meal_progress, s.served, s.total));
        message.setText(s.message);
        message.setTextColor(ContextCompat.getColor(this,
                s.phase == ServingSession.Phase.PAUSED || s.phase == ServingSession.Phase.STOPPED
                        ? R.color.status_bad : R.color.ink_soft));

        boolean canThank = s.canThank();
        boolean ended = s.phase == ServingSession.Phase.FINISHED || s.phase == ServingSession.Phase.STOPPED;
        thankButton.setEnabled(canThank);
        thankButton.setAlpha(canThank ? 1f : 0.35f);
        thankButton.setText(s.phase == ServingSession.Phase.FINISHED ? getString(R.string.meal_finished_big)
                : getString(R.string.meal_thank));
        if (s.phase == ServingSession.Phase.FINISHED) thankButton.setAlpha(1f);

        resumeButton.setVisibility(s.phase == ServingSession.Phase.PAUSED ? View.VISIBLE : View.GONE);
        againButton.setVisibility(ended ? View.VISIBLE : View.GONE);
        stopButton.setVisibility(ended ? View.GONE : View.VISIBLE);

        if (s.isServing()) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
}
