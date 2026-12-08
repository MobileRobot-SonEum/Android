package com.damum.daycaretemi;

import android.content.Intent;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.damum.daycaretemi.ai.AiModeActivity;
import com.damum.daycaretemi.meal.MealServingActivity;
import com.damum.daycaretemi.robot.RobotController;
import com.damum.daycaretemi.server.ConnectionTestActivity;
import com.damum.daycaretemi.server.ControlChannel;
import com.damum.daycaretemi.ui.MenuGrid;
import com.damum.daycaretemi.ui.MenuItem;

import java.util.Arrays;
import java.util.List;

/**
 * 메인화면 (시작화면의 "시작"에서 진입): 기능 카드 격자.
 * <p><b>기능 추가:</b> {@link #features()}에 MenuItem 한 줄을 추가한다. 화면(Activity)이 아직 없으면 target에 null → "준비 중".
 * <p>응급 대응은 여기 버튼이 아니라 앱 전체에서 항상 켜져 있다 ({@code safety.EmergencyMonitor}).
 * <p>교사용: 오른쪽 위 상태 글자를 길게 누르면 서버 연결 테스트 화면.
 */
public class MainActivity extends AppCompatActivity {

    private static final int COLUMNS = 3;

    private RobotController robot;
    private ControlChannel channel;
    private TextView statusText;
    private boolean robotReady;
    private ControlChannel.State channelState = ControlChannel.State.NOT_CONFIGURED;

    private final RobotController.Listener robotListener = new RobotController.Listener() {
        @Override
        public void onReadyChanged(boolean ready) {
            robotReady = ready;
            renderStatus();
        }
    };

    private final ControlChannel.Listener channelListener = new ControlChannel.Listener() {
        @Override
        public void onStateChanged(ControlChannel.State state, String detail) {
            channelState = state;
            renderStatus();
        }
    };

    /** 메인화면 기능 목록. 순서대로 3칸씩 배치된다. */
    private List<MenuItem> features() {
        return Arrays.asList(
                new MenuItem("🎮", getString(R.string.feature_game), "숨바꼭질 · 기억 놀이",
                        ContextCompat.getColor(this, R.color.card_game), GameMenuActivity.class),
                new MenuItem("🍱", getString(R.string.feature_meal), "간식·식판 나눠 주기",
                        ContextCompat.getColor(this, R.color.card_meal), MealServingActivity.class),
                new MenuItem("📹", getString(R.string.feature_call), "엄마 아빠와 화상 통화",
                        ContextCompat.getColor(this, R.color.card_call), null),
                new MenuItem("💬", getString(R.string.feature_ai), "선생님 AI · 친구 테미",
                        ContextCompat.getColor(this, R.color.card_ai), AiModeActivity.class)
        );
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        robot = DaycareApp.robot(this);
        channel = DaycareApp.channel(this);
        statusText = findViewById(R.id.status_text);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        MenuGrid.render(this, findViewById(R.id.feature_grid), features(), COLUMNS);

        statusText.setOnLongClickListener(v -> {
            startActivity(new Intent(this, ConnectionTestActivity.class));
            return true;
        });
        FlavorModule.attachDevTools(this, findViewById(R.id.dev_container));
    }

    @Override
    protected void onStart() {
        super.onStart();
        robot.addListener(robotListener);
        channel.addListener(channelListener);
    }

    @Override
    protected void onStop() {
        robot.removeListener(robotListener);
        channel.removeListener(channelListener);
        super.onStop();
    }

    private void renderStatus() {
        String server;
        switch (channelState) {
            case CONNECTED: server = "서버 연결됨"; break;
            case CONNECTING: case RECONNECTING: server = "서버 연결 중"; break;
            case NOT_CONFIGURED: server = "서버 설정 없음"; break;
            default: server = "서버 끊김";
        }
        statusText.setText((robotReady ? "● temi 연결됨" : "○ temi 대기 중") + "\n● " + server);
        boolean allOk = robotReady && channelState == ControlChannel.State.CONNECTED;
        statusText.setTextColor(ContextCompat.getColor(this, allOk ? R.color.status_ok : R.color.status_wait));
    }
}
