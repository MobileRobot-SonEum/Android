package com.damum.daycaretemi.cleanup;

import android.Manifest;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.view.TextureView;

import androidx.appcompat.app.AppCompatActivity;

import com.damum.daycaretemi.DaycareApp;
import com.damum.daycaretemi.R;
import com.damum.daycaretemi.robot.RobotController;

/**
 * 한 번 촬영한 회색 바닥에서 눈에 띄는 물체가 남았는지 대략 확인하는 '장난감 구조대'.
 * AI 서버 없음. 로봇은 정지 상태에서만 촬영하며 아이 얼굴은 저장하지 않는다.
 */
public final class CleanupGameActivity extends AppCompatActivity {
    private static final int CAMERA_REQUEST = 704;
    // Robot head angle: negative degrees means looking down on temi.
    private static final int DEFAULT_HEAD_ANGLE = -20;
    private static final int MIN_HEAD_ANGLE = -25;
    private static final int MAX_HEAD_ANGLE = -10;
    private static final int HEAD_STEP = 5;
    private static final long HEAD_SETTLE_MS = 1500L;
    // 짧은 프레임 수집으로 현재 바닥 상태만 추정한다. 사전 사진은 받지 않는다.
    private static final long FIRST_CAPTURE_CHECK_MS = 650L;
    private static final long CAPTURE_RETRY_MS = 180L;
    private static final long CAPTURE_MAX_WAIT_MS = 2700L;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final CleanupGameEngine game = new CleanupGameEngine();

    private RobotController robot;
    private CleanupCamera camera;
    private TextView instruction, cameraStatus, progressText, roomInfo, deviceInfo, headAngleText;
    private ProgressBar progress;
    private Button primary, manual, switchCamera, restart, exit, headDown, headUp;
    private boolean busy = false;
    private boolean active = false;
    private Runnable speechFinished;
    private String expectedSpeech;
    private long speechSequence = 0;
    private String note = "";
    private int headAngle = DEFAULT_HEAD_ANGLE;
    private boolean headCommanded = false;
    private long headSettlesAtMs = 0L;
    private long captureSequence = 0L;

    private final RobotController.Listener robotListener = new RobotController.Listener() {
        @Override public void onReadyChanged(boolean ready) {
            if (ready && active && !headCommanded) applyHeadAngle();
            refresh();
        }
        @Override public void onSpeechStatus(String text, RobotController.SpeechStatus status) {
            if (expectedSpeech != null && expectedSpeech.equals(text)
                    && status != RobotController.SpeechStatus.STARTED) {
                finishSpeech(speechSequence);
            }
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.activity_cleanup_game);
        robot = DaycareApp.robot(this);
        instruction = findViewById(R.id.cleanup_instruction);
        roomInfo = findViewById(R.id.cleanup_room_info);
        deviceInfo = findViewById(R.id.cleanup_device_info);
        roomInfo.setText(CleanupAreaConfig.roomDescription() + "\n" + CleanupAreaConfig.detectionScope());
        // 모델명은 Android의 일반 기기명이다. V2/V3의 정확한 제품 판별과는 다를 수 있다.
        deviceInfo.setText("기기: " + Build.MODEL + " · Android " + Build.VERSION.RELEASE
                + " (API " + Build.VERSION.SDK_INT + ")");
        cameraStatus = findViewById(R.id.cleanup_camera_status);
        headAngleText = findViewById(R.id.cleanup_head_angle);
        headDown = findViewById(R.id.cleanup_head_down);
        headUp = findViewById(R.id.cleanup_head_up);
        progressText = findViewById(R.id.cleanup_progress_text);
        progress = findViewById(R.id.cleanup_progress);
        primary = findViewById(R.id.cleanup_primary);
        manual = findViewById(R.id.cleanup_manual);
        switchCamera = findViewById(R.id.cleanup_switch_camera);
        restart = findViewById(R.id.cleanup_restart);
        exit = findViewById(R.id.cleanup_exit);
        TextureView preview = findViewById(R.id.cleanup_camera_preview);
        camera = new CleanupCamera(this, preview, (ready, reason) -> {
            cameraStatus.setText(reason + (ready
                    ? " · 회색 바닥이 네모 안에 보이도록 맞춰주세요"
                    : " · 재시도하거나 선생님이 수동 완료 가능"));
            refresh();
        });
        headDown.setOnClickListener(v -> adjustHeadAngle(-HEAD_STEP));
        headUp.setOnClickListener(v -> adjustHeadAngle(HEAD_STEP));
        primary.setOnClickListener(v -> {
            if (game.getStage() == CleanupGameEngine.Stage.DONE
                    || game.getStage() == CleanupGameEngine.Stage.MANUAL_DONE) {
                cancelSpeech();
                game.restart();
                note = "다음 구조 미션을 시작해보자!";
                refresh();
            } else if (game.getStage() == CleanupGameEngine.Stage.READY) {
                if (game.begin()) {
                    note = "장난감을 바구니로 옮긴 후 정리 상태를 확인해주세요.";
                    speakOneWay("큰일 났어! 장난감 블록 친구들이 집을 잃고 울고 있어! 친구들, 너희들의 도움이 필요해! 블록들을 바구니로 데려다줄래?");
                }
                refresh();
            } else {
                startCapture();
            }
        });
        manual.setOnClickListener(v -> {
            final boolean startingManual = game.getStage() == CleanupGameEngine.Stage.READY;
            new AlertDialog.Builder(this)
                    .setTitle(startingManual ? "카메라 없이 시작" : "선생님 확인")
                    .setMessage(startingManual
                            ? "카메라 없이 놀이를 진행할까요? 완료할 때 선생님이 확인해주세요."
                            : "정리를 직접 확인하고 완료할까요? 카메라 점수는 기록되지 않습니다.")
                    .setPositiveButton(startingManual ? "게임 시작" : "완료", (d, which) -> {
                        cancelSpeech();
                        if (startingManual) {
                            game.startManualMode();
                            note = "카메라 없이 진행 중. 정리 후 선생님이 완료 버튼을 눌러주세요.";
                            speakOneWay("큰일 났어! 장난감 블록 친구들이 집을 잃고 울고 있어! 너희들의 도움이 필요해! 블록을 바구니로 데려다줄래?");
                        } else if (game.finishManually()) {
                            note = "선생님이 직접 확인하여 완료했어요.";
                            speakOneWay("친구들 고마워! 블록 친구들이 모두 집으로 돌아왔어!");
                        }
                        refresh();
                    })
                    .setNegativeButton("취소", null).show();
        });
        switchCamera.setOnClickListener(v -> {
            cancelSpeech();
            camera.nextCamera();
            note = "카메라를 변경했어요. 회색 바닥을 네모 안에 맞춰주세요.";
            refresh();
        });
        restart.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("처음부터 다시 시작")
                .setMessage("게임을 처음부터 다시 시작할까요?")
                .setPositiveButton("다시 시작", (d, which) -> {
                    cancelSpeech();
                    game.restart();
                    camera.clearSamples();
                    note = "준비됐으면 게임 시작을 눌러주세요.";
                    refresh();
                })
                .setNegativeButton("취소", null).show());
        exit.setOnClickListener(v -> finish());
        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        note = "바닥 촬영 준비는 필요 없어요. 곧바로 게임을 시작해 주세요.";
        refresh();
    }

    @Override protected void onStart() {
        super.onStart();
        active = true;
        robot.addListener(robotListener);
        // 정리 게임 중에는 로봇이 움직이지 않도록 보수적으로 처리.
        if (robot.isReady()) {
            robot.stopMovement();
            applyHeadAngle();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            camera.setAllowed(true);
        } else {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_REQUEST);
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == CAMERA_REQUEST) {
            boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
            camera.setAllowed(granted);
            if (!granted) {
                cameraStatus.setText("카메라 권한 없음 · 설정에서 허용하거나 선생님이 수동 완료해주세요.");
                refresh();
            }
        }
    }

    @Override protected void onPause() {
        camera.close();
        cancelSpeech();
        super.onPause();
    }

    @Override protected void onStop() {
        active = false;
        // Release the head angle when leaving this activity; other temi tasks may use it.
        if (headCommanded && robot.isReady()) robot.tiltHead(0);
        headCommanded = false;
        robot.removeListener(robotListener);
        super.onStop();
    }

    @Override protected void onDestroy() {
        camera.close();
        cancelSpeech();
        super.onDestroy();
    }

    /** 카메라 미리보기에 정리 구역이 잘 들어오도록 자동으로 고개를 내린다. */
    private void applyHeadAngle() {
        if (!active || !robot.isReady()) return;
        headCommanded = true;
        headSettlesAtMs = SystemClock.elapsedRealtime() + HEAD_SETTLE_MS;
        camera.clearSamples();
        robot.tiltHead(headAngle);
        note = "촬영 구역을 바라보도록 고개를 조절하고 있어요.";
        handler.postDelayed(() -> { if (active) refresh(); }, HEAD_SETTLE_MS + 100L);
        refresh();
    }

    private void adjustHeadAngle(int delta) {
        if (busy || !robot.isReady()) return;
        int next = Math.max(MIN_HEAD_ANGLE, Math.min(MAX_HEAD_ANGLE, headAngle + delta));
        if (next == headAngle) return;
        headAngle = next;
        // 사전 기준 사진은 없으므로 각도를 바꾸더라도 게임 진행 상태를 초기화하지 않는다.
        camera.clearSamples();
        applyHeadAngle();
        note = "고개 각도를 변경했어요. 정리 구역이 화면 네모 안에 보이는지 확인해주세요.";
        refresh();
    }

    private void startCapture() {
        if (busy || game.getStage() != CleanupGameEngine.Stage.CLEANING) return;
        if (game.isManualMode()) {
            note = "수동 진행 중입니다. 선생님이 완료 버튼으로 확인해주세요.";
            refresh();
            return;
        }
        if (!camera.isReady()) {
            note = "카메라가 연결되지 않았어요. 다시 연결하거나 수동 완료해주세요.";
            refresh();
            return;
        }
        if (SystemClock.elapsedRealtime() < headSettlesAtMs) {
            note = "테미가 고개를 내리고 있어요. 잠시 뒤 다시 눌러주세요.";
            refresh();
            return;
        }
        busy = true;
        final CleanupGameEngine.Stage stage = game.getStage();
        long seq = ++captureSequence;
        note = "정리 구역을 확인할게요. 장난감 세상에서 잠깐 벗어나주세요!";
        refresh();
        // 첫 촬영에서만 전체 문장을 사용한다. 재확인 때는 짧게 안내해 시연을 매끄럽게 한다.
        String line = game.getAttempts() == 0
                ? "친구들이 모두 집으로 돌아갔는지 확인할게! 내가 잘 확인할 수 있도록 모두 장난감 세상에서 벗어나 줄래?"
                : "블록 친구들이 모두 돌아왔는지 다시 확인할게! 잠깐 뒤로 물러나 줘!";
        speakThen(line, () -> handler.postDelayed(() -> beginFrameCollection(seq, stage), 900L));
    }

    private void beginFrameCollection(long seq, CleanupGameEngine.Stage stage) {
        if (!active || seq != captureSequence || game.getStage() != stage) return;
        camera.clearSamples();
        final long started = SystemClock.elapsedRealtime();
        handler.postDelayed(() -> checkCapturedFrames(seq, stage, started), FIRST_CAPTURE_CHECK_MS);
    }

    /** Retry briefly while the preview gathers four fresh frames, never wait indefinitely. */
    private void checkCapturedFrames(long seq, CleanupGameEngine.Stage stage, long started) {
        if (!active || seq != captureSequence || game.getStage() != stage) return;
        float fraction = camera.isReady() ? camera.stableFloorVisibleFraction() : -1f;
        if (fraction < 0f && camera.isReady()
                && SystemClock.elapsedRealtime() - started < CAPTURE_MAX_WAIT_MS) {
            handler.postDelayed(() -> checkCapturedFrames(seq, stage, started), CAPTURE_RETRY_MS);
            return;
        }
        finishCapture(fraction);
    }

    private void finishCapture(float floorVisibleFraction) {
        busy = false;
        if (floorVisibleFraction < 0f) {
            note = "바닥과 물체를 구별하기 어려워요. 네모 안에 회색 바닥을 맞추고 다시 확인해주세요.";
            refresh();
            return;
        }
        CleanupGameEngine.Verdict verdict = game.evaluate(floorVisibleFraction);
        if (verdict == CleanupGameEngine.Verdict.COMPLETE) {
            note = "미션 성공! 블록 친구들이 집으로 돌아왔어요!";
            busy = true;
            speakThen("와! 블록 친구들이 무사히 집으로 돌아왔어! 모두 고마워! 장난감 구조대 대성공!",
                    () -> { busy = false; refresh(); });
        } else if (verdict == CleanupGameEngine.Verdict.INCOMPLETE) {
            note = "회색 바닥과 다른 물체가 아직 보여요. 조금 더 정리해 볼까요?";
            busy = true;
            int attempt = game.getAttempts();
            String msg = attempt % 2 == 1
                    ? "어어, 블록 친구들이 아직 집을 못 찾아서 울고 있어! 너희들의 도움이 더 필요해! 조금만 더 도와줄래?"
                    : "우와, 많이 깨끗해졌네! 그런데 몇몇 블록 친구들은 아직 밖에 있대. 모두 집으로 데려다주자!";
            speakThen(msg, () -> { busy = false; refresh(); });
        } else {
            note = "카메라 판정이 불안정해요. 잠깐 뒤에 다시 확인해주세요.";
        }
        refresh();
    }

    private void speakOneWay(String text) {
        if (robot.isReady()) robot.speak(text);
    }

    /** Wait for a TTS completion event; a bounded timeout prevents deadlocks. */
    private void speakThen(String text, Runnable after) {
        // Replace a previous speech waiter without resetting the capture's busy flag.
        // Old TTS timeout callbacks are harmless because speechSequence changes.
        speechSequence++;
        long id = speechSequence;
        expectedSpeech = text;
        speechFinished = after;
        if (robot.isReady()) {
            robot.speak(text);
            long fallbackMs = Math.min(18000L, Math.max(6000L, text.length() * 180L + 2000L));
            handler.postDelayed(() -> finishSpeech(id), fallbackMs);
        } else {
            handler.postDelayed(() -> finishSpeech(id), 1000L);
        }
    }

    private void finishSpeech(long id) {
        if (id != speechSequence || speechFinished == null) return;
        Runnable done = speechFinished;
        speechFinished = null;
        expectedSpeech = null;
        if (active) done.run();
    }

    private void cancelSpeech() {
        speechSequence++;
        captureSequence++; // invalidate any pending frame-capture callback
        speechFinished = null;
        expectedSpeech = null;
        busy = false;
        handler.removeCallbacksAndMessages(null);
    }

    private void refresh() {
        CleanupGameEngine.Stage stage = game.getStage();
        boolean done = stage == CleanupGameEngine.Stage.DONE || stage == CleanupGameEngine.Stage.MANUAL_DONE;
        if (stage == CleanupGameEngine.Stage.READY) {
            primary.setText("게임 시작!");
            instruction.setText("장난감 블록 친구들을 구조하러 가요! 시작 전 사진은 필요 없어요. " + note);
        } else if (stage == CleanupGameEngine.Stage.CLEANING) {
            primary.setText(game.isManualMode() ? "선생님 확인을 기다려요" : "정리 상태 확인");
            instruction.setText("장난감을 바구니로 정리한 뒤 버튼을 눌러주세요. " + note);
        } else {
            primary.setText("한 번 더 하기");
            instruction.setText("장난감 구조대 미션 완료! " + note);
        }
        int value = game.getLastFloorVisiblePercent();
        progress.setProgress(Math.max(0, value));
        if (value >= 0 && stage != CleanupGameEngine.Stage.MANUAL_DONE) {
            progressText.setText("바닥이 드러난 정도(추정): " + value + "% · 검사 " + game.getAttempts() + "회");
        } else if (stage == CleanupGameEngine.Stage.MANUAL_DONE) {
            progressText.setText("선생님 수동 확인 완료 · 카메라 점수 없음");
        } else {
            progressText.setText("바닥 상태: 아직 확인 전 (사진 준비 불필요)");
        }
        boolean headMoving = SystemClock.elapsedRealtime() < headSettlesAtMs;
        primary.setEnabled(!busy && (done || stage == CleanupGameEngine.Stage.READY
                || (!headMoving && camera.isReady() && !game.isManualMode())));
        headAngleText.setText("카메라 고개 각도: " + headAngle + "° (아래 방향은 음수)");
        headDown.setEnabled(!busy && robot.isReady() && headAngle > MIN_HEAD_ANGLE);
        headUp.setEnabled(!busy && robot.isReady() && headAngle < MAX_HEAD_ANGLE);
        manual.setEnabled(!busy && !done);
        manual.setText(stage == CleanupGameEngine.Stage.READY ? "카메라 없이 시작" : "수동 완료");
        switchCamera.setEnabled(!busy && camera.getCameraCount() > 1);
        restart.setEnabled(!busy);
        exit.setEnabled(true);
    }
}
