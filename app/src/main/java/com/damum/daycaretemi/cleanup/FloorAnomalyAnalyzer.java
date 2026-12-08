package com.damum.daycaretemi.cleanup;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 회색 바닥에 다른 색/명도의 덩어리가 있는지 현재 영상 한 번만으로 추정한다.
 * 장난감 인식 모델이 아니며 사진 저장·전송·사전 촬영이 필요 없다.
 * 카메라 프레임 중앙의 사각형 안에 회색 바닥이 대부분 보일 때만 사용한다.
 */
public final class FloorAnomalyAnalyzer {
    private FloorAnomalyAnalyzer() { }
    private static final int COLS = 30;
    private static final int ROWS = 24;
    public static final int SIZE = COLS * ROWS;
    private static final float X0 = .18f, X1 = .82f, Y0 = .17f, Y1 = .83f;

    public static final class Frame {
        final byte[] y = new byte[SIZE];
        final byte[] u = new byte[SIZE];
        final byte[] v = new byte[SIZE];
    }

    /** 적은 픽셀만 추출해 로봇 CPU 부담을 낮춘다. NV21의 방향은 카메라 프리뷰 설정과 일치해야 한다. */
    public static Frame fromNv21(byte[] nv21, int width, int height) {
        if (nv21 == null || width < 64 || height < 64 || (width & 1) != 0 || (height & 1) != 0
                || nv21.length < (long) width * height * 3 / 2) return null;
        Frame f = new Frame();
        int pixels = width * height;
        for (int row = 0; row < ROWS; row++) {
            int py = even((int) (height * (Y0 + (Y1 - Y0) * (row + .5f) / ROWS)));
            py = Math.min(height - 2, Math.max(0, py));
            for (int col = 0; col < COLS; col++) {
                int px = even((int) (width * (X0 + (X1 - X0) * (col + .5f) / COLS)));
                px = Math.min(width - 2, Math.max(0, px));
                int idx = row * COLS + col;
                int uv = pixels + py / 2 * width + px;
                f.y[idx] = nv21[py * width + px];
                f.v[idx] = nv21[uv];
                f.u[idx] = nv21[uv + 1];
            }
        }
        return f;
    }

    /**
     * 현재 프레임의 가장자리에서 회색 바닥의 대표 명도·색을 찾는다.
     * 결과는 ROI에서 '바닥처럼 보이는 비율' (0~1)이며 정리 개선율이나 물체 인식 정확도가 아니다.
     * 바닥 모델을 얻기 어렵다면 -1로 반환한다.
     */
    public static float visibleFloorFraction(Frame f) {
        if (f == null) return -1f;
        int[] histogram = new int[16];
        int grayEdgeSamples = 0;
        for (int r = 0; r < ROWS; r++) {
            for (int c = 0; c < COLS; c++) {
                if (!edge(r, c)) continue;
                int i = r * COLS + c;
                if (!grayish(f, i)) continue;
                histogram[(f.y[i] & 255) / 16]++;
                grayEdgeSamples++;
            }
        }
        // 가장자리에도 어느 정도 회색 바닥이 보이지 않으면 비교 근거가 부족하다.
        if (grayEdgeSamples < 30) return -1f;
        int bestBin = 0;
        for (int k = 1; k < histogram.length; k++) if (histogram[k] > histogram[bestBin]) bestBin = k;
        if (histogram[bestBin] < 13) return -1f;
        int floorY = 0, floorU = 0, floorV = 0, n = 0;
        for (int r = 0; r < ROWS; r++) {
            for (int c = 0; c < COLS; c++) {
                if (!edge(r, c)) continue;
                int i = r * COLS + c;
                int y = f.y[i] & 255;
                if (grayish(f, i) && Math.abs(y - (bestBin * 16 + 8)) <= 24) {
                    floorY += y;
                    floorU += f.u[i] & 255;
                    floorV += f.v[i] & 255;
                    n++;
                }
            }
        }
        if (n < 20) return -1f;
        floorY /= n;
        floorU /= n;
        floorV /= n;
        // 너무 어둡거나 과노출되면 회색 바닥과 물체를 구별하기 어렵다.
        if (floorY < 36 || floorY > 226) return -1f;

        boolean[] detected = new boolean[SIZE];
        int rawCount = 0;
        for (int i = 0; i < SIZE; i++) {
            int dy = Math.abs((f.y[i] & 255) - floorY);
            int du = Math.abs((f.u[i] & 255) - floorU);
            int dv = Math.abs((f.v[i] & 255) - floorV);
            // 큰 색상 차이 또는 명도 차이. 작은 그림자는 성공을 막지 않도록 느슨하게 적용한다.
            detected[i] = du + dv > 34 || dy > 45;
            if (detected[i]) rawCount++;
        }
        // 화면 대부분이 다른 재질/사람으로 가려지면 단순 회색 바닥으로 판단하지 않는다.
        if (rawCount > SIZE * .79f) return -1f;
        // 노이즈와 얇은 타일 이음새는 장난감처럼 취급하지 않는다.
        boolean[] visited = new boolean[SIZE];
        int objects = 0;
        int[] queue = new int[SIZE];
        for (int i = 0; i < SIZE; i++) {
            if (!detected[i] || visited[i]) continue;
            int head = 0, tail = 0;
            queue[tail++] = i;
            visited[i] = true;
            while (head < tail) {
                int p = queue[head++], r = p / COLS, c = p % COLS;
                for (int dr = -1; dr <= 1; dr++) {
                    for (int dc = -1; dc <= 1; dc++) {
                        int rr = r + dr, cc = c + dc;
                        if (rr < 0 || rr >= ROWS || cc < 0 || cc >= COLS) continue;
                        int t = rr * COLS + cc;
                        if (detected[t] && !visited[t]) { visited[t] = true; queue[tail++] = t; }
                    }
                }
            }
            if (tail >= 5) objects += tail;
        }
        return 1f - objects / (float) SIZE;
    }

    /** 짧게 수집한 최신 프레임 결과들이 비슷하면 중간값을 사용한다. */
    public static float stableVisibleFloorFraction(List<Frame> frames) {
        if (frames == null || frames.size() < 4) return -1f;
        List<Float> results = new ArrayList<>();
        for (Frame frame : frames) {
            float value = visibleFloorFraction(frame);
            if (value >= 0f) results.add(value);
        }
        if (results.size() < 4) return -1f;
        Collections.sort(results);
        // 움직이는 사람, 그림자가 지나가면 판정을 보류한다.
        if (results.get(results.size() - 1) - results.get(0) > .16f) return -1f;
        return results.get(results.size() / 2);
    }

    private static boolean grayish(Frame f, int i) {
        return Math.abs((f.u[i] & 255) - 128) + Math.abs((f.v[i] & 255) - 128) <= 34;
    }
    private static boolean edge(int r, int c) {
        return r < 3 || r >= ROWS - 3 || c < 4 || c >= COLS - 4;
    }
    private static int even(int n) { return n & ~1; }
}
