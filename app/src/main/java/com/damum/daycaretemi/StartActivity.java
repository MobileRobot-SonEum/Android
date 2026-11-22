package com.damum.daycaretemi;

import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.damum.daycaretemi.robot.RobotController;

/** 시작화면 (런처): 앱 이름 + 시작 버튼 → 메인화면. temi가 연결되면 한 번 인사한다. */
public class StartActivity extends AppCompatActivity {

    private static final String TAG = "DaycareTemi";
    private static final String KEY_GREETED = "greeted";

    private RobotController robot;
    private TextView statusText;
    private boolean greeted;

    private final RobotController.Listener robotListener = new RobotController.Listener() {
        @Override
        public void onReadyChanged(boolean ready) {
            Log.i(TAG, "onReadyChanged: " + ready);
            statusText.setText(ready ? R.string.status_connected : R.string.status_waiting);
            statusText.setTextColor(ContextCompat.getColor(StartActivity.this,
                    ready ? R.color.status_ok : R.color.ink_soft));
            if (ready && !greeted) {
                greeted = true;
                robot.speak("안녕하세요");
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_start);
        robot = DaycareApp.robot(this);
        statusText = findViewById(R.id.status_text);
        if (savedInstanceState != null) greeted = savedInstanceState.getBoolean(KEY_GREETED);
        findViewById(R.id.btn_start).setOnClickListener(v ->
                startActivity(new Intent(this, MainActivity.class)));
    }

    @Override
    protected void onStart() {
        super.onStart();
        robot.addListener(robotListener);
    }

    @Override
    protected void onStop() {
        robot.removeListener(robotListener);
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(KEY_GREETED, greeted);
    }
}
