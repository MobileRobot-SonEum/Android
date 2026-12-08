package com.damum.daycaretemi.cleanup;

import java.util.List;

/**
 * A simple, offline gray-floor background comparator. This estimates the fraction
 * of the original floor that is visible; it does NOT detect toy identities/counts.
 * The floor must be reasonably plain and the camera must stay still.
 */
public final class FloorDifferenceAnalyzer {
    private FloorDifferenceAnalyzer() { }
    private static final int COLS = 30;
    private static final int ROWS = 24;
    public static final int SIZE = COLS * ROWS;
    private static final float X0 = .18f, X1 = .82f, Y0 = .17f, Y1 = .83f;

    public static final class Frame {
        final byte[] y = new byte[SIZE];
        final byte[] u = new byte[SIZE];
        final byte[] v = new byte[SIZE];
    }

    /** Capture a small sampled area of an NV21 camera preview; no image is stored. */
    public static Frame fromNv21(byte[] nv21, int width, int height) {
        if (nv21 == null || width < 64 || height < 64
                || (width & 1) != 0 || (height & 1) != 0
                || nv21.length < (long) width * height * 3 / 2) return null;
        Frame frame = new Frame();
        int pixels = width * height;
        for (int row = 0; row < ROWS; row++) {
            int py = even((int) (height * (Y0 + (Y1 - Y0) * (row + .5f) / ROWS)));
            py = Math.min(height - 2, Math.max(0, py));
            for (int col = 0; col < COLS; col++) {
                int px = even((int) (width * (X0 + (X1 - X0) * (col + .5f) / COLS)));
                px = Math.min(width - 2, Math.max(0, px));
                int idx = row * COLS + col;
                int uvIndex = pixels + (py / 2) * width + px;
                frame.y[idx] = nv21[py * width + px];
                frame.v[idx] = nv21[uvIndex];
                frame.u[idx] = nv21[uvIndex + 1];
            }
        }
        return frame;
    }

    /** Average several stable frames to create the clean-floor reference. */
    public static Frame reference(List<Frame> frames) {
        if (frames == null || frames.size() < 4) return null;
        if (difference(frames.get(0), frames.get(frames.size() - 1)) > .14f) return null;
        Frame ref = new Frame();
        for (int i = 0; i < SIZE; i++) {
            int yy = 0, uu = 0, vv = 0;
            for (Frame f : frames) {
                yy += f.y[i] & 255;
                uu += f.u[i] & 255;
                vv += f.v[i] & 255;
            }
            ref.y[i] = (byte) (yy / frames.size());
            ref.u[i] = (byte) (uu / frames.size());
            ref.v[i] = (byte) (vv / frames.size());
        }
        return ref;
    }

    /** Rough changed-area estimate (0..1), compensating for uniform light changes. */
    public static float difference(Frame empty, Frame current) {
        if (empty == null || current == null) return -1f;
        int[] lightDelta = new int[SIZE];
        for (int i = 0; i < SIZE; i++) {
            lightDelta[i] = (current.y[i] & 255) - (empty.y[i] & 255);
        }
        java.util.Arrays.sort(lightDelta);
        int globalLightChange = lightDelta[SIZE / 2];
        if (Math.abs(globalLightChange) > 45) return -1f; // too much lighting change
        int changed = 0;
        for (int i = 0; i < SIZE; i++) {
            int dY = Math.abs((current.y[i] & 255) - (empty.y[i] & 255) - globalLightChange);
            int dU = Math.abs((current.u[i] & 255) - (empty.u[i] & 255));
            int dV = Math.abs((current.v[i] & 255) - (empty.v[i] & 255));
            // Loose thresholds favor a smooth game, not a high-precision image diagnosis.
            if (dY > 32 || dU + dV > 42) changed++;
        }
        return (float) changed / SIZE;
    }

    public static float visibleFloorFraction(Frame empty, Frame current) {
        float changed = difference(empty, current);
        return changed < 0f ? -1f : 1f - changed;
    }

    private static int even(int n) { return n & ~1; }
}
