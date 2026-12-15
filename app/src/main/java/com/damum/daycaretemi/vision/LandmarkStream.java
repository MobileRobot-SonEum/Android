package com.damum.daycaretemi.vision;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.SurfaceTexture;
import android.graphics.YuvImage;
import android.hardware.Camera;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import android.view.WindowManager;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;

import com.damum.daycaretemi.BuildConfig;
import com.damum.daycaretemi.safety.CryResponseSession;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * temi 전면 카메라 → 노트북 MediaPipe 스트리밍 서버({@code stream_server.py}, /stream) → 좌표 → {@link CryingCues}.
 * 화면 미리보기 없이(SurfaceTexture만) 카메라를 연다. 앱 전체에 하나 ({@code EmergencyMonitor}가 만든다).
 *
 * <p><b>개인정보:</b> 프레임은 노트북으로만 보내고 temi에 저장하지 않는다. 노트북 서버는 이미지를 저장하지 않지만
 * 좌표를 메모리에 쌓으므로 끝낼 때 {@code {"cmd":"reset"}}을 보내 비운다(save는 보내지 않는다).
 * <p>프로토콜: 바이너리 = 18바이트 big-endian 헤더(seq u32 | captureTs i64 | rotation u16 | w u16 | h u16) + JPEG(반전 없는 원본).
 */
@SuppressWarnings("deprecation")
public final class LandmarkStream implements CryResponseSession.Vision {

    private static final String TAG = "LandmarkStream";
    private static final int REQ_W = 640, REQ_H = 480;
    private static final int JPEG_QUALITY = 70;
    /** 결과를 기다리지 않고 다음 프레임을 보내는 최대 간격 (서버는 최신 프레임만 처리) */
    private static final long MIN_FRAME_INTERVAL_MS = 150;
    private static final long RESULT_WAIT_MS = 600;
    /** 시작 후 이 시간 안에 첫 결과가 없으면 실패로 본다 */
    private static final long FIRST_RESULT_TIMEOUT_MS = 6_000;

    private final Context app;
    private final String url;
    private final Handler main = new Handler(Looper.getMainLooper());

    private HandlerThread thread;
    private Handler worker;
    private Camera camera;
    private SurfaceTexture texture;
    private WebSocket socket;
    private CryResponseSession.FrameSink sink;
    private int rotation;
    private int width, height;
    private int seq;
    private volatile long lastSentMs;
    private volatile long lastResultMs;
    private volatile boolean connected;
    private volatile int session;   // stop/start가 겹칠 때 이전 콜백을 버리기 위한 번호

    private final Runnable firstResultTimeout = () -> fail("노트북 서버에서 결과가 오지 않아요");

    public LandmarkStream(Context context) {
        this.app = context.getApplicationContext();
        this.url = BuildConfig.VISION_STREAM_URL.trim();
    }

    /** 설정 문제 설명, 없으면 null */
    public String problem() {
        if (url.isEmpty()) return "vision.streamUrl 없음";
        if (!url.startsWith("ws://") && !url.startsWith("wss://")) return "vision.streamUrl은 ws:// 주소";
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            return "카메라 권한 없음";
        return null;
    }

    @Override public boolean available() {
        return problem() == null;
    }

    @Override public void start(CryResponseSession.FrameSink sink) {
        stop();
        this.sink = sink;
        final int my = ++session;
        String why = problem();
        if (why != null) {
            main.post(() -> deliverError(my, why));
            return;
        }
        thread = new HandlerThread("LandmarkStream");
        thread.start();
        worker = new Handler(thread.getLooper());
        connected = false;
        lastResultMs = 0;
        seq = 0;

        OkHttpClient client = new OkHttpClient.Builder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.SECONDS)
                .pingInterval(10, TimeUnit.SECONDS)
                .build();
        socket = client.newWebSocket(new Request.Builder().url(url).build(), new WebSocketListener() {
            @Override public void onOpen(@NonNull WebSocket ws, @NonNull Response response) {
                if (my != session) return;
                connected = true;
                Log.i(TAG, "노트북 서버 연결됨");
            }

            @Override public void onMessage(@NonNull WebSocket ws, @NonNull String text) {
                if (my != session) return;
                onResult(my, text);
            }

            @Override public void onFailure(@NonNull WebSocket ws, @NonNull Throwable t, Response r) {
                if (my != session) return;
                Log.w(TAG, "연결 실패: " + t.getClass().getSimpleName());
                main.post(() -> fail("노트북 서버에 연결하지 못했어요"));
            }

            @Override public void onClosed(@NonNull WebSocket ws, int code, @NonNull String reason) {
                if (my != session) return;
                main.post(() -> fail("노트북 서버 연결이 끊겼어요"));
            }
        });
        worker.post(() -> openCamera(my));
        main.postDelayed(firstResultTimeout, FIRST_RESULT_TIMEOUT_MS);
    }

    @Override public void stop() {
        session++;
        main.removeCallbacks(firstResultTimeout);
        sink = null;
        if (socket != null) {
            try {
                socket.send("{\"cmd\":\"reset\"}");   // 노트북 메모리의 좌표 기록 비우기
            } catch (RuntimeException ignored) { }
            socket.close(1000, "done");
            socket = null;
        }
        connected = false;
        final Handler w = worker;
        final HandlerThread t = thread;
        worker = null;
        thread = null;
        if (w != null) {
            w.post(this::closeCamera);
            w.post(t::quitSafely);
        }
    }

    // ------------------------------------------------------------------ 카메라 (worker 스레드)

    private void openCamera(int my) {
        if (my != session) return;
        try {
            int id = 0;
            Camera.CameraInfo ci = new Camera.CameraInfo();
            for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
                Camera.getCameraInfo(i, ci);
                if (ci.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) { id = i; break; }
            }
            Camera.getCameraInfo(id, ci);
            boolean front = ci.facing == Camera.CameraInfo.CAMERA_FACING_FRONT;
            camera = Camera.open(id);
            Camera.Parameters p = camera.getParameters();
            Camera.Size size = closest(p.getSupportedPreviewSizes());
            p.setPreviewSize(size.width, size.height);
            p.setPreviewFormat(ImageFormat.NV21);
            List<String> focus = p.getSupportedFocusModes();
            if (focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO)) {
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO);
            }
            camera.setParameters(p);
            width = size.width;
            height = size.height;
            int degrees = displayDegrees();
            // 프레임(반전 없음)을 똑바로 세우는 시계방향 회전 — Temi_test_1 LegacyCameraSource와 같은 규칙
            rotation = front ? (ci.orientation + degrees) % 360 : (ci.orientation - degrees + 360) % 360;
            texture = new SurfaceTexture(10);
            camera.setPreviewTexture(texture);
            int buf = width * height * 3 / 2;
            for (int i = 0; i < 3; i++) camera.addCallbackBuffer(new byte[buf]);
            camera.setPreviewCallbackWithBuffer((data, cam) -> {
                try {
                    onFrame(my, data);
                } finally {
                    cam.addCallbackBuffer(data);
                }
            });
            camera.startPreview();
            Log.i(TAG, "카메라 시작 " + width + "x" + height + " rot=" + rotation);
        } catch (Exception e) {
            Log.w(TAG, "카메라 시작 실패: " + e.getClass().getSimpleName());
            closeCamera();
            main.post(() -> {
                if (my == session) fail("카메라를 열지 못했어요 (다른 화면이 쓰는 중일 수 있음)");
            });
        }
    }

    private void onFrame(int my, byte[] nv21) {
        if (my != session || !connected || socket == null || nv21 == null) return;
        long now = SystemClock.uptimeMillis();
        boolean waiting = lastSentMs > lastResultMs;
        if (now - lastSentMs < MIN_FRAME_INTERVAL_MS) return;
        if (waiting && now - lastSentMs < RESULT_WAIT_MS) return;
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream(64 * 1024);
        new YuvImage(nv21, ImageFormat.NV21, width, height, null)
                .compressToJpeg(new Rect(0, 0, width, height), JPEG_QUALITY, jpeg);
        byte[] body = jpeg.toByteArray();
        ByteBuffer msg = ByteBuffer.allocate(18 + body.length);   // 기본 big-endian
        msg.putInt(seq++);
        msg.putLong(now);
        msg.putShort((short) rotation);
        msg.putShort((short) width);
        msg.putShort((short) height);
        msg.put(body);
        lastSentMs = now;
        WebSocket ws = socket;
        if (ws != null) ws.send(ByteString.of(msg.array()));
    }

    private void closeCamera() {
        if (camera != null) {
            try { camera.setPreviewCallbackWithBuffer(null); camera.stopPreview(); } catch (RuntimeException ignored) { }
            try { camera.release(); } catch (RuntimeException ignored) { }
            camera = null;
        }
        if (texture != null) {
            texture.release();
            texture = null;
        }
    }

    // ------------------------------------------------------------------ 결과

    private void onResult(int my, String text) {
        try {
            JSONObject o = new JSONObject(text);
            if (!"result".equals(o.optString("type"))) return;
            lastResultMs = SystemClock.uptimeMillis();
            CryingCues.Result r = CryingCues.evaluate(floats(o.optJSONArray("pose")), floats(o.optJSONArray("face")));
            main.post(() -> {
                if (my != session) return;
                main.removeCallbacks(firstResultTimeout);
                CryResponseSession.FrameSink s = sink;
                if (s != null) s.onFrame(r);
            });
        } catch (Exception e) {
            Log.w(TAG, "결과 해석 실패: " + e.getClass().getSimpleName());
        }
    }

    private static float[] floats(JSONArray a) {
        if (a == null) return null;
        float[] f = new float[a.length()];
        for (int i = 0; i < f.length; i++) f[i] = (float) a.optDouble(i, -1);
        return f;
    }

    private void fail(String reason) {
        deliverError(session, reason);
    }

    private void deliverError(int my, String reason) {
        if (my != session) return;
        CryResponseSession.FrameSink s = sink;
        stop();
        if (s != null) s.onVisionError(reason);
    }

    private int displayDegrees() {
        WindowManager wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
        int r = wm == null ? Surface.ROTATION_0 : wm.getDefaultDisplay().getRotation();
        switch (r) {
            case Surface.ROTATION_90: return 90;
            case Surface.ROTATION_180: return 180;
            case Surface.ROTATION_270: return 270;
            default: return 0;
        }
    }

    private static Camera.Size closest(List<Camera.Size> sizes) {
        Camera.Size best = sizes.get(0);
        for (Camera.Size s : sizes) {
            if (Math.abs(s.width * s.height - REQ_W * REQ_H) < Math.abs(best.width * best.height - REQ_W * REQ_H)) best = s;
        }
        return best;
    }
}
