package com.damum.daycaretemi.safety;

import androidx.annotation.Nullable;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * SoundSense 메시지({@code kinder.cry.v2}, SoundSense/docs/소리_API_명세.md) → temi 울음 이벤트로 바꾸는 규칙.
 * JSON 해석은 {@link CryAudioLink}가 하고, 여기서는 판단만 한다 (Android 없음 → verification/에서 시험).
 *
 * <p>명세 8장의 읽는 순서를 따르되, 울음 자체와 방향을 나눠 판단한다:
 * <ol>
 *   <li>소리가 안 들어오면({@code sensor.last_audio_sec}가 없거나 2초 초과) 아무것도 믿지 않는다 → 무시.</li>
 *   <li>{@code crying == true}, {@code cry}가 있고 phase가 final·track, 처음 보는 {@code event_id} → <b>새 울음</b>.
 *       (end는 울음이 그친 것. 같은 event_id는 같은 울음이라 한 번만)</li>
 *   <li>방향은 <b>보정됨 + 경고 없음 + conf ≥ 0.5</b>일 때만(명세 7장 "돌릴 만함") {@code -theta}(temi turnBy, +왼쪽).
 *       아니면 울음은 받되 방향은 null → temi는 돌지 않고 정면부터 살핀다.
 *       보정 안 됨({@code sensor.calibrated=false})이어도 울음 판별은 보정과 무관하므로 울음은 받는다.</li>
 * </ol>
 */
public final class CrySignal {

    public static final String SCHEMA = "kinder.cry.v2";
    /** 명세 7장 "돌릴 만함" 기준 */
    public static final float MIN_TURN_CONF = 0.5f;
    /** 명세 4장: 마지막 소리에서 2초를 넘으면 끊긴 것 */
    public static final float MAX_AUDIO_AGE_SEC = 2f;
    private static final int REMEMBER_IDS = 50;

    /** SoundSense 메시지 값 (빠진 값은 null) */
    public static final class Reading {
        public boolean crying;
        /** sensor.last_audio_sec */
        @Nullable public Float audioAgeSec;
        /** sensor.calibrated */
        public boolean calibrated;
        /** cry 객체가 있었는지 */
        public boolean hasCry;
        @Nullable public String eventId;
        @Nullable public String phase;
        @Nullable public Float score;
        @Nullable public Float theta;
        @Nullable public Float conf;
        public List<String> warn = Collections.emptyList();
    }

    /** 받아들인 울음 */
    public static final class Decision {
        public final String eventId;
        /** temi turnBy 기준(+왼쪽) = -theta. 믿을 수 없으면 null */
        @Nullable public final Float directionDeg;
        @Nullable public final Float confidence;
        /** 방향을 안 쓰는 이유 (로그·화면용), 쓰면 null */
        @Nullable public final String noTurnReason;

        Decision(String eventId, @Nullable Float directionDeg, @Nullable Float confidence, @Nullable String noTurnReason) {
            this.eventId = eventId;
            this.directionDeg = directionDeg;
            this.confidence = confidence;
            this.noTurnReason = noTurnReason;
        }
    }

    private final ArrayDeque<String> seenOrder = new ArrayDeque<>();
    private final Set<String> seen = new HashSet<>();

    /** 마이크 소리가 들어오고 있는지 */
    public static boolean audioAlive(Reading r) {
        return r.audioAgeSec != null && r.audioAgeSec <= MAX_AUDIO_AGE_SEC;
    }

    /** 새 울음이면 Decision, 아니면 null. 같은 event_id는 한 번만 받는다 */
    @Nullable
    public Decision accept(Reading r) {
        if (!audioAlive(r)) return null;
        if (!r.crying || !r.hasCry || r.eventId == null || r.eventId.isEmpty()) return null;
        if (!"final".equals(r.phase) && !"track".equals(r.phase)) return null;
        if (seen.contains(r.eventId)) return null;
        remember(r.eventId);

        String why = noTurnReason(r);
        Float dir = why == null ? SafetyEvent.normalizeDegrees(-r.theta) : null;
        return new Decision(r.eventId, dir, r.score, why);
    }

    @Nullable
    static String noTurnReason(Reading r) {
        if (!r.calibrated) return "방향 보정 안 됨";
        if (!r.warn.isEmpty()) {
            StringBuilder sb = new StringBuilder("경고 ");   // String.join은 API 26부터라 쓰지 않음 (temi는 API 23)
            for (int i = 0; i < r.warn.size(); i++) sb.append(i == 0 ? "" : ",").append(r.warn.get(i));
            return sb.toString();
        }
        if (r.theta == null) return "방향 값 없음";
        if (r.conf == null || r.conf < MIN_TURN_CONF) return "방향 신뢰도 낮음";
        return null;
    }

    private void remember(String id) {
        seen.add(id);
        seenOrder.addLast(id);
        while (seenOrder.size() > REMEMBER_IDS) seen.remove(seenOrder.removeFirst());
    }
}
