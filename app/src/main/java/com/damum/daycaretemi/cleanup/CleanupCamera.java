package com.damum.daycaretemi.cleanup;

import android.app.Activity;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.os.SystemClock;
import android.view.Surface;
import android.view.TextureView;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 구형 temi(Android 6 포함)를 고려한 Camera1 구현.
 * 카메라 접근 가능 여부는 반드시 실기기에서 검증해야 한다.
 * 프레임은 파일이나 서버에 저장/전송하지 않는다.
 */
@SuppressWarnings("deprecation")
public final class CleanupCamera implements TextureView.SurfaceTextureListener {
    public interface Listener {
        void onCameraReady(boolean ready, String reason);
    }

    private static final int MAX_SAMPLES = 12;
    private static final long SAMPLE_INTERVAL_MS = 180;
    private static final long FRESH_MS = 2300;

    private final Activity activity;
    private final TextureView preview;
    private final Listener listener;
    private Camera camera;
    private int cameraId = 0;
    private boolean allowed = false;
    private long lastSampleMs = 0L;
    private final ArrayDeque<TimedSample> samples = new ArrayDeque<>();
    private FloorDifferenceAnalyzer.Frame emptyReference;

    private static final class TimedSample {
        final long time;
        final FloorDifferenceAnalyzer.Frame frame;
        TimedSample(long time, FloorDifferenceAnalyzer.Frame frame) { this.time = time; this.frame = frame; }
    }

    public CleanupCamera(Activity activity, TextureView preview, Listener listener) {
        this.activity = activity;
        this.preview = preview;
        this.listener = listener;
        preview.setSurfaceTextureListener(this);
    }

    /** CAMERA 런타임 권한이 허용되었을 때만 true. */
    public void setAllowed(boolean value) {
        allowed = value;
        if (allowed) openIfPossible();
        else close();
    }

    public boolean isReady() { return camera != null; }
    public int getCameraId() { return cameraId; }
    public int getCameraCount() {
        try { return Camera.getNumberOfCameras(); }
        catch (RuntimeException ex) { return 0; }
    }

    public void nextCamera() {
        int count = getCameraCount();
        if (count < 2) return;
        close();
        cameraId = (cameraId + 1) % count;
        openIfPossible();
    }

    public void openIfPossible() {
        if (!allowed || !preview.isAvailable() || camera != null) return;
        try {
            camera = Camera.open(cameraId);
            if (camera == null) throw new IllegalStateException("카메라를 열 수 없음");
            Camera.Parameters p = camera.getParameters();
            if (p.getSupportedPreviewFormats() != null
                    && !p.getSupportedPreviewFormats().contains(ImageFormat.NV21)) {
                throw new IllegalStateException("NV21 프리뷰 미지원");
            }
            p.setPreviewFormat(ImageFormat.NV21);
            Camera.Size chosen = null;
            for (Camera.Size size : p.getSupportedPreviewSizes()) {
                if (chosen == null || Math.abs(size.width * size.height - 640 * 480)
                        < Math.abs(chosen.width * chosen.height - 640 * 480)) chosen = size;
            }
            if (chosen != null) p.setPreviewSize(chosen.width, chosen.height);
            camera.setParameters(p);
            Camera.Size actual = camera.getParameters().getPreviewSize();
            camera.setDisplayOrientation(getDisplayOrientation(cameraId));
            camera.setPreviewTexture(preview.getSurfaceTexture());
            clearSamples();
            camera.setPreviewCallback((data, cam) -> {
                if (data == null) return;
                long t = SystemClock.elapsedRealtime();
                if (t - lastSampleMs < SAMPLE_INTERVAL_MS) return;
                lastSampleMs = t;
                FloorDifferenceAnalyzer.Frame frame = FloorDifferenceAnalyzer.fromNv21(
                        data, actual.width, actual.height);
                if (frame == null) return;
                synchronized (CleanupCamera.this) {
                    samples.addLast(new TimedSample(t, frame));
                    while (samples.size() > MAX_SAMPLES) samples.removeFirst();
                }
            });
            camera.startPreview();
            listener.onCameraReady(true, "카메라 " + cameraId + " 연결됨");
        } catch (Exception ex) {
            close();
            listener.onCameraReady(false, "카메라 시작 실패: " + ex.getClass().getSimpleName());
        }
    }

    /** Save a clean, still gray floor background from several fresh camera frames. */
    public synchronized boolean captureEmptyReference() {
        List<FloorDifferenceAnalyzer.Frame> frames = freshFrames();
        FloorDifferenceAnalyzer.Frame ref = FloorDifferenceAnalyzer.reference(frames);
        if (ref == null) return false;
        emptyReference = ref;
        return true;
    }

    public synchronized boolean hasEmptyReference() { return emptyReference != null; }

    /** Return visible empty-floor fraction. Negative value means unreliable frame. */
    public synchronized float stableCoverage() {
        if (camera == null || emptyReference == null) return -1f;
        List<FloorDifferenceAnalyzer.Frame> frames = freshFrames();
        if (frames.size() < 4) return -1f;
        List<Float> values = new ArrayList<>();
        for (FloorDifferenceAnalyzer.Frame frame : frames) {
            float fraction = FloorDifferenceAnalyzer.visibleFloorFraction(emptyReference, frame);
            if (fraction < 0f) return -1f;
            values.add(fraction);
        }
        Collections.sort(values);
        if (values.get(values.size() - 1) - values.get(0) > .14f) return -1f;
        return values.get(values.size() / 2);
    }

    private List<FloorDifferenceAnalyzer.Frame> freshFrames() {
        long now = SystemClock.elapsedRealtime();
        List<FloorDifferenceAnalyzer.Frame> result = new ArrayList<>();
        for (TimedSample s : samples) {
            if (now - s.time <= FRESH_MS) result.add(s.frame);
        }
        return result;
    }

    public synchronized void clearSamples() {
        samples.clear();
        lastSampleMs = 0L;
    }

    public synchronized void resetCalibration() {
        emptyReference = null;
        clearSamples();
    }

    public void close() {
        if (camera != null) {
            try { camera.setPreviewCallback(null); camera.stopPreview(); } catch (RuntimeException ignored) { }
            try { camera.release(); } catch (RuntimeException ignored) { }
            camera = null;
        }
        resetCalibration();
    }

    private int getDisplayOrientation(int id) {
        Camera.CameraInfo info = new Camera.CameraInfo();
        Camera.getCameraInfo(id, info);
        int rotation = activity.getWindowManager().getDefaultDisplay().getRotation();
        int degrees;
        switch (rotation) {
            case Surface.ROTATION_90: degrees = 90; break;
            case Surface.ROTATION_180: degrees = 180; break;
            case Surface.ROTATION_270: degrees = 270; break;
            default: degrees = 0;
        }
        if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
            return (360 - ((info.orientation + degrees) % 360)) % 360;
        }
        return (info.orientation - degrees + 360) % 360;
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { openIfPossible(); }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) { }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { close(); return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture s) { }
}
