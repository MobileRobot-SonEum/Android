package com.damum.daycaretemi.cleanup;

import android.Manifest;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.view.TextureView;

import androidx.appcompat.app.AppCompatActivity;

import com.damum.daycaretemi.DaycareApp;
import com.damum.daycaretemi.R;
import com.damum.daycaretemi.robot.RobotController;

/**
 * 회색 바닥의 정리 전후를 대략 비교하는 '장난감 구조대'.
 * AI 서버 없음. 로봇은 정지 상태에서만 촬영하며 아이 얼굴은 저장하지 않는다.
 */
public final class CleanupGameActivity extends AppCompatActivity {
    private static final int CAMERA_REQUEST = 704;
    private static final long AFTER_SPEECH_SETTLE_MS = 1900L;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final CleanupGameEngine game = new CleanupGameEngine();

    private RobotController robot;
    private CleanupCamera camera;
    private TextView instruction, cameraStatus, progressText, roomInfo, deviceInfo;
    private ProgressBar progress;
    private Button primary, manual, switchCamera, restart, exit;
    private boolean busy = false;
    private boolean active = false;
    private Runnable speechFinished;
    private String expectedSpeech;
    private long speechSequence = 0;
    private String note = "";

    private final RobotController.Listener robotListener = new RobotController.Listener() {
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
        progressText = findViewById(R.id.cleanup_progress_text);
        progress = findViewById(R.id.cleanup_progress);
        primary = findViewById(R.id.cleanup_primary);
        manual = findViewById(R.id.cleanup_manual);
        switchCamera = findViewById(R.id.cleanup_switch_camera);
        restart = findViewById(R.id.cleanup_restart);
        exit = findViewById(R.id.cleanup_exit);
        TextureView preview = findViewById(R.id.cleanup_camera_preview);
        camera = new CleanupCamera(this, preview, (ready, reason) -> {
            if (ready && game.getStage() != CleanupGameEngine.Stage.EMPTY_REFERENCE
                    && !game.isManualMode() && !camera.hasEmptyReference()) {
                game.restartCalibration();
                note = "카메라가 다시 연결되어 빈 바닥부터 새로 촬영해요.";
            }
            cameraStatus.setText(reason + (ready ? " · 회색 바닥 정리 구역을 중앙에 맞춰주세요" : " · 수동 완료 가능"));
            refresh();
        });
        primary.setOnClickListener(v -> {
            if (game.getStage() == CleanupGameEngine.Stage.DONE
                    || game.getStage() == CleanupGameEngine.Stage.MANUAL_DONE) {
                game.againWithSameCameraPosition();
                note = "카메라 위치를 바꾸지 말고 블록을 다시 펼쳐 촬영해주세요.";
                refresh();
            } else {
                startCapture();
            }
        });
        manual.setOnClickListener(v -> {
            final boolean startingManual = game.getStage() == CleanupGameEngine.Stage.EMPTY_REFERENCE
                    || game.getStage() == CleanupGameEngine.Stage.TOYS_REFERENCE;
            new AlertDialog.Builder(this)
                    .setTitle(startingManual ? "카메라 없는 게임" : "선생님 확인")
                    .setMessage(startingManual
                            ? "카메라 점수 없이 장난감을 정리하는 게임을 시작할까요? 정리 후 선생님이 완료 버튼을 누릅니다."
                            : "정리를 직접 확인하고 게임을 완료할까요? 카메라 점수는 기록되지 않습니다.")
                    .setPositiveButton(startingManual ? "게임 시작" : "완료", (d, which) -> {
                        cancelSpeech();
                        if (startingManual) {
                            game.startManualMode();
                            note = "카메라 없이 진행 중. 정리 후 선생님이 완료를 눌러주세요.";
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
            game.restartCalibration();
            note = "카메라를 변경했으니 빈 회색 바닥부터 다시 촬영해주세요.";
            refresh();
        });
        restart.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle("처음부터 다시 시작")
                .setMessage("빈 바닥 촬영부터 다시 진행할까요?")
                .setPositiveButton("다시 시작", (d, which) -> {
                    cancelSpeech();
                    game.restartCalibration();
                    camera.resetCalibration();
                    note = "블록 없는 회색 바닥을 먼저 촬영해주세요.";
                    refresh();
                })
                .setNegativeButton("취소", null).show());
        exit.setOnClickListener(v -> finish());
        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        note = "처음에는 블록 없는 회색 바닥 정리 구역을 보여주세요.";
        refresh();
    }

    @Override protected void onStart() {
        super.onStart();
        active = true;
        robot.addListener(robotListener);
        // 정리 게임 중에는 로봇이 움직이지 않도록 보수적으로 처리.
        if (robot.isReady()) robot.stopMovement();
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
        robot.removeListener(robotListener);
        super.onStop();
    }

    @Override protected void onDestroy() {
        camera.close();
        cancelSpeech();
        super.onDestroy();
    }

    private void startCapture() {
        if (busy) return;
        if (game.isManualMode()) {
            note = "수동 진행 모드입니다. 선생님이 완료 버튼으로 확인해주세요.";
            refresh();
            return;
        }
        if (!camera.isReady()) {
            note = "카메라가 아직 연결되지 않았어요. 카메라 전환·권한을 확인하거나 수동 완료해주세요.";
            refresh();
            return;
        }
        String msg;
        switch (game.getStage()) {
            case EMPTY_REFERENCE:
                msg = "친구들, 블록이 없는 바닥을 먼저 보여줄래? 이 모습을 기억할게!";
                break;
            case TOYS_REFERENCE:
                msg = "블록 친구들을 바닥에 놓았니? 정리 전 모습을 살펴볼게!";
                break;
            case CLEANING:
                msg = "친구들이 모두 집으로 돌아갔는지 확인할게! 내가 잘 확인할 수 있도록 모두 장난감 세상에서 벗어나 줄래?";
                break;
            default: return;
        }
        busy = true;
        note = "촬영 준비 중... 잠깐 움직이지 말아주세요.";
        refresh();
        speakThen(msg, () -> {
            // 촬영 안내 전부터 쌓여 있던 프레임은 버리고, 안내가 끝난 뒤 새 화면만 검사한다.
            camera.clearSamples();
            handler.postDelayed(() -> {
            if (!active) return;
            if (game.getStage() == CleanupGameEngine.Stage.EMPTY_REFERENCE) {
                if (camera.captureEmptyReference()) finishCapture(1f);
                else finishCapture(-1f);
            } else {
                finishCapture(camera.stableCoverage());
            }
            }, AFTER_SPEECH_SETTLE_MS);
        });
    }

    private void finishCapture(float fraction) {
        busy = false;
        if (fraction < 0f) {
            note = "영상이 흔들리거나 조명이 크게 변했어요. 같은 위치에서 다시 촬영해주세요.";
            refresh();
            return;
        }
        if (game.getStage() == CleanupGameEngine.Stage.EMPTY_REFERENCE) {
            if (game.setEmptyReference(fraction)) {
                note = "빈 회색 바닥 기준 저장 완료! 이제 블록을 정리 구역에 놓아주세요.";
                busy = true;
                speakThen("좋아! 이제 장난감 블록 친구들을 바닥 정리 구역에 모아줄래?",
                        () -> { busy = false; refresh(); });
            } else {
                note = "빈 바닥 촬영이 불안정해요. 아이들이 잠시 비켜준 뒤 다시 촬영해요.";
            }
        } else if (game.getStage() == CleanupGameEngine.Stage.TOYS_REFERENCE) {
            if (game.setToysReference(fraction)) {
                note = "정리 전 모습 저장 완료. 이제 장난감을 바구니로 옮겨주세요!";
                busy = true;
                speakThen("큰일 났어! 장난감 블록 친구들이 집을 잃고 울고 있어! 친구들, 너희들의 도움이 필요해! 블록들을 바구니로 데려다줄래?",
                        () -> { busy = false; refresh(); });
            } else {
                note = "정리 전후 차이가 작아요. 정리 구역에 블록을 더 펼치거나 카메라 방향을 확인해주세요.";
            }
        } else if (game.getStage() == CleanupGameEngine.Stage.CLEANING) {
            CleanupGameEngine.Verdict verdict = game.evaluate(fraction);
            if (verdict == CleanupGameEngine.Verdict.COMPLETE) {
                note = "미션 성공! 블록 친구들이 집으로 돌아왔어요!";
                busy = true;
                speakThen("와! 블록 친구들이 무사히 집으로 돌아왔어! 모두 고마워! 장난감 구조대 대성공!",
                        () -> { busy = false; refresh(); });
            } else if (verdict == CleanupGameEngine.Verdict.INCOMPLETE) {
                note = "아직 조금 남았어요. 블록 친구들이 바구니에 들어가도록 더 도와주세요.";
                busy = true;
                final int attempt = game.getAttempts();
                String msg = attempt % 2 == 1
                        ? "어어, 블록 친구들이 아직 집을 못 찾아서 울고 있어! 너희들의 도움이 더 필요해! 조금만 더 도와줄래?"
                        : "우와, 많이 깨끗해졌네! 그런데 몇몇 블록 친구들은 아직 밖에 있대. 모두 집으로 데려다주자!";
                speakThen(msg, () -> { busy = false; refresh(); });
            } else {
                note = "촬영 기준이 달라졌어요. 로봇 위치와 조명을 확인하고 재촬영해주세요.";
            }
        }
        refresh();
    }

    private void speakOneWay(String text) {
        if (robot.isReady()) robot.speak(text);
    }

    /** 완료 콜백을 우선 사용하고, 누락 시 최대 9초 후 다음 단계 진행. */
    private void speakThen(String text, Runnable after) {
        cancelSpeech();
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
        speechFinished = null;
        expectedSpeech = null;
        busy = false;
        handler.removeCallbacksAndMessages(null);
    }

    private void refresh() {
        CleanupGameEngine.Stage s = game.getStage();
        String prompt;
        switch (s) {
            case EMPTY_REFERENCE:
                prompt = "① 블록이 없는 회색 바닥을 중앙에 보여주세요. " + note;
                primary.setText("빈 바닥 촬영");
                break;
            case TOYS_REFERENCE:
                prompt = "② 블록을 회색 바닥 정리 구역에 놓아주세요. " + note;
                primary.setText("정리 전 촬영");
                break;
            case CLEANING:
                prompt = "③ 블록을 바구니에 정리한 뒤 확인해주세요. " + note;
                primary.setText(game.isManualMode() ? "카메라 측정 없음" : "정리 상태 확인");
                break;
            default:
                prompt = "④ 장난감 구조대 미션 완료! " + note;
                primary.setText("한 번 더 하기");
        }
        instruction.setText(prompt);
        int value = game.getLastProgress();
        progress.setProgress(Math.max(0, value));
        if (value >= 0 && s != CleanupGameEngine.Stage.MANUAL_DONE) {
            progressText.setText("정리 진행률(추정): " + value + "% · 촬영 " + game.getAttempts() + "회");
        } else if (s == CleanupGameEngine.Stage.MANUAL_DONE) {
            progressText.setText("선생님 수동 확인 완료 · 카메라 점수 없음");
        } else {
            progressText.setText("정리 진행률: 아직 측정 전");
        }
        boolean done = s == CleanupGameEngine.Stage.DONE || s == CleanupGameEngine.Stage.MANUAL_DONE;
        primary.setEnabled(!busy && (done || (camera.isReady() && !game.isManualMode())));
        manual.setEnabled(!busy && !done);
        manual.setText((s == CleanupGameEngine.Stage.EMPTY_REFERENCE || s == CleanupGameEngine.Stage.TOYS_REFERENCE)
                ? "수동으로 진행" : "수동 완료");
        switchCamera.setEnabled(!busy && camera.getCameraCount() > 1);
        restart.setEnabled(!busy);
        exit.setEnabled(true);
    }
}
