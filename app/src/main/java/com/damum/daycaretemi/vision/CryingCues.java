package com.damum.daycaretemi.vision;

import java.util.ArrayDeque;
import java.util.Locale;

/**
 * 노트북 MediaPipe Holistic 좌표(한 프레임) → "우는 모습" 점수. Android 없음 → verification/에서 시험.
 *
 * <p>소리로 이미 울음을 들은 뒤 <b>그 방향의 어떤 사람이 우는 아이인지 확인</b>하는 용도라 규칙은 단순하게 둔다.
 * 학습한 모델이 아니라 표정·자세 규칙이므로 실제 아이로 임계값을 조정해야 한다.
 * <ul>
 *   <li>우는 얼굴: 입을 크게 벌림 + 눈을 찡그림/감음 (얼굴 좌표가 있을 때)</li>
 *   <li>손을 얼굴로: 손목·검지가 코·눈 가까이 (눈 비비기, 얼굴 가리기)</li>
 *   <li>고개 숙임: 코가 어깨선 가까이 내려옴 (웅크리고 우는 자세)</li>
 * </ul>
 * 좌표는 정규화(0~1) xy 평탄 배열. 노트북 서버({@code stream_server.py})의 result 메시지 형식을 그대로 받는다:
 * pose = 33점(66개), face = 눈썹·눈·입 부분집합 92점(184개, 아래 F_* 위치).
 */
public final class CryingCues {

    /** 이 점수 이상이면 그 프레임은 "우는 모습" */
    public static final float CRY_SCORE = 0.5f;

    // Pose 33점 인덱스 (MediaPipe)
    static final int P_NOSE = 0, P_LEFT_EYE = 2, P_RIGHT_EYE = 5, P_L_SHOULDER = 11, P_R_SHOULDER = 12,
            P_L_WRIST = 15, P_R_WRIST = 16, P_L_INDEX = 19, P_R_INDEX = 20;

    // face 부분집합 안의 위치 (FaceMesh 원래 번호 → 서버가 정렬한 부분집합 위치)
    static final int F_LIP_TOP = 2;        // 13
    static final int F_LIP_BOTTOM = 3;     // 14
    static final int F_MOUTH_L = 13;       // 61
    static final int F_MOUTH_R = 57;       // 291
    static final int F_EYE1_TOP = 38;      // 159
    static final int F_EYE1_BOTTOM = 31;   // 145
    static final int F_EYE1_OUT = 5;       // 33
    static final int F_EYE1_IN = 29;       // 133
    static final int F_EYE2_TOP = 82;      // 386
    static final int F_EYE2_BOTTOM = 75;   // 374
    static final int F_EYE2_IN = 73;       // 362
    static final int F_EYE2_OUT = 49;      // 263
    static final int FACE_POINTS = 92;

    /** 입 벌림 = 윗입술~아랫입술 / 입 너비 */
    static final float MOUTH_OPEN = 0.35f;
    static final float MOUTH_WIDE_OPEN = 0.45f;
    /** 눈 뜸 = 눈 위~아래 / 눈 너비. 이 값 이하면 찡그림·감음 */
    static final float EYES_SQUEEZED = 0.18f;
    /** 손~얼굴 거리 / 어깨 너비 */
    static final float HAND_NEAR_FACE = 0.7f;
    /** (어깨선 y - 코 y) / 어깨 너비. 이 값보다 작으면 고개 숙임 */
    static final float HEAD_DOWN = 0.25f;

    private CryingCues() {}

    /** 한 프레임 판별 결과 */
    public static final class Result {
        public final boolean personVisible;
        /** 0~1 */
        public final float score;
        /** 사람의 가로 위치 0(왼쪽)~1(오른쪽), 사람이 없으면 -1 */
        public final float centerX;
        /** 화면 표시·디버그용 근거 (예: "우는 얼굴, 손→얼굴") — 좌표 원본은 담지 않는다 */
        public final String cues;

        Result(boolean personVisible, float score, float centerX, String cues) {
            this.personVisible = personVisible;
            this.score = score;
            this.centerX = centerX;
            this.cues = cues;
        }

        public boolean crying() {
            return personVisible && score >= CRY_SCORE;
        }

        public static final Result NOBODY = new Result(false, 0f, -1f, "");

        @Override
        public String toString() {
            return personVisible
                    ? String.format(Locale.ROOT, "score=%.2f x=%.2f [%s]", score, centerX, cues)
                    : "nobody";
        }
    }

    /**
     * @param pose 33점 xy (66개) 또는 null(사람 없음)
     * @param face 얼굴 부분집합 92점 xy (184개) 또는 null(얼굴 못 찾음)
     */
    public static Result evaluate(float[] pose, float[] face) {
        if (pose == null || pose.length < 66) return Result.NOBODY;
        boolean noseIn = inFrame(pose, P_NOSE);
        boolean shouldersIn = inFrame(pose, P_L_SHOULDER) && inFrame(pose, P_R_SHOULDER);
        if (!noseIn && !shouldersIn) return Result.NOBODY;

        float centerX = noseIn ? x(pose, P_NOSE) : (x(pose, P_L_SHOULDER) + x(pose, P_R_SHOULDER)) / 2f;
        float shoulderW = shouldersIn ? dist(pose, P_L_SHOULDER, pose, P_R_SHOULDER) : 0f;
        if (shoulderW < 1e-3f && inFrame(pose, P_LEFT_EYE) && inFrame(pose, P_RIGHT_EYE)) {
            shoulderW = dist(pose, P_LEFT_EYE, pose, P_RIGHT_EYE) * 3f;   // 어깨가 안 보이면 눈 사이 거리로 대신
        }

        float score = 0f;
        StringBuilder why = new StringBuilder();

        // 1) 얼굴 표정
        if (face != null && face.length >= FACE_POINTS * 2) {
            float mouth = ratio(face, F_LIP_TOP, F_LIP_BOTTOM, F_MOUTH_L, F_MOUTH_R);
            float eye1 = ratio(face, F_EYE1_TOP, F_EYE1_BOTTOM, F_EYE1_OUT, F_EYE1_IN);
            float eye2 = ratio(face, F_EYE2_TOP, F_EYE2_BOTTOM, F_EYE2_IN, F_EYE2_OUT);
            float eyes = (eye1 + eye2) / 2f;
            boolean squeezed = eyes > 0f && eyes <= EYES_SQUEEZED;
            if (mouth >= MOUTH_OPEN && squeezed) {
                score += 0.6f;
                add(why, "우는 얼굴");
            } else if (mouth >= MOUTH_WIDE_OPEN) {
                score += 0.25f;
                add(why, "입 크게 벌림");
            } else if (squeezed) {
                score += 0.15f;
                add(why, "눈 찡그림");
            }
        }

        // 2) 손을 얼굴로 (눈 비비기·얼굴 가리기)
        if (shoulderW > 1e-3f && noseIn) {
            int hands = 0;
            if (handNearFace(pose, P_L_WRIST, P_L_INDEX, shoulderW)) hands++;
            if (handNearFace(pose, P_R_WRIST, P_R_INDEX, shoulderW)) hands++;
            if (hands > 0) {
                score += hands == 2 ? 0.5f : 0.45f;
                add(why, hands == 2 ? "두 손→얼굴" : "손→얼굴");
            }
        }

        // 3) 고개 숙임
        if (noseIn && shouldersIn && shoulderW > 1e-3f) {
            float shoulderY = (y(pose, P_L_SHOULDER) + y(pose, P_R_SHOULDER)) / 2f;
            if ((shoulderY - y(pose, P_NOSE)) / shoulderW < HEAD_DOWN) {
                score += 0.3f;
                add(why, "고개 숙임");
            }
        }

        return new Result(true, Math.min(1f, score), centerX, why.toString());
    }

    /**
     * 최근 프레임 몇 장으로 판정을 안정시킨다 (한 장짜리 오검출 방지).
     * 최근 {@link #WINDOW}장 중 {@link #NEEDED}장 이상 우는 모습이면 확정.
     */
    public static final class Tracker {
        public static final int WINDOW = 5;
        public static final int NEEDED = 3;

        private final ArrayDeque<Result> recent = new ArrayDeque<>();
        private int frames;
        private int framesWithPerson;

        public void add(Result r) {
            recent.addLast(r);
            while (recent.size() > WINDOW) recent.removeFirst();
            frames++;
            if (r.personVisible) framesWithPerson++;
        }

        public boolean confirmed() {
            int n = 0;
            for (Result r : recent) if (r.crying()) n++;
            return n >= NEEDED;
        }

        /** 최근 프레임에서 사람이 보인 곳의 평균 가로 위치, 없으면 -1 */
        public float targetX() {
            float sum = 0f;
            int n = 0;
            for (Result r : recent) {
                if (r.personVisible) {
                    sum += r.centerX;
                    n++;
                }
            }
            return n == 0 ? -1f : sum / n;
        }

        /** 지금까지 받은 프레임 수 / 사람이 보인 프레임 수 (reset 전까지 누적) */
        public int frames() { return frames; }
        public int framesWithPerson() { return framesWithPerson; }

        /** 로봇이 돌아서 화면이 바뀌었을 때 */
        public void reset() {
            recent.clear();
            frames = 0;
            framesWithPerson = 0;
        }
    }

    // ------------------------------------------------------------------ 계산

    private static boolean handNearFace(float[] p, int wrist, int index, float shoulderW) {
        float limit = HAND_NEAR_FACE * shoulderW;
        for (int h : new int[]{wrist, index}) {
            if (!inFrame(p, h)) continue;
            if (dist(p, h, p, P_NOSE) <= limit) return true;
            if (inFrame(p, P_LEFT_EYE) && dist(p, h, p, P_LEFT_EYE) <= limit) return true;
            if (inFrame(p, P_RIGHT_EYE) && dist(p, h, p, P_RIGHT_EYE) <= limit) return true;
        }
        return false;
    }

    /** dist(a,b) / dist(c,d), 분모가 0이면 0 */
    private static float ratio(float[] f, int a, int b, int c, int d) {
        float den = dist(f, c, f, d);
        return den < 1e-4f ? 0f : dist(f, a, f, b) / den;
    }

    private static boolean inFrame(float[] p, int i) {
        float x = x(p, i), y = y(p, i);
        return x >= 0f && x <= 1f && y >= 0f && y <= 1f;
    }

    private static float x(float[] p, int i) { return p[i * 2]; }

    private static float y(float[] p, int i) { return p[i * 2 + 1]; }

    private static float dist(float[] p, int i, float[] q, int j) {
        float dx = x(p, i) - x(q, j), dy = y(p, i) - y(q, j);
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    private static void add(StringBuilder sb, String s) {
        if (sb.length() > 0) sb.append(", ");
        sb.append(s);
    }
}
