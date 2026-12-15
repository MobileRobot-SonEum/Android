package com.damum.daycaretemi.safety;

import androidx.annotation.Nullable;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 울음 분석기({@code kinder.cry.v2}, 팀원 '소리_API_명세.md') 상태 → temi 울음 이벤트로 바꾸는 규칙.
 * JSON 해석은 {@link CryAudioLink}가 하고, 여기서는 판단만 한다 (Android 없음 → verification/에서 시험).
 *
 * <ul>
 *   <li>새 울음 = {@code crying == true} 이고 {@code last.cry == true} 인데 처음 보는 {@code event_id}.
 *       1초 폴링이라 final을 놓치고 track을 먼저 볼 수 있으므로 phase는 final·track 모두 받는다 (end·early·cancel은 무시).</li>
 *   <li>방향: {@code turn_by}(temi turnBy 값, +왼쪽)를 쓰고, 없으면 {@code -theta}.
 *       다만 {@code conf < 0.35}이거나 회전 금지 경고가 있으면 <b>울음은 받되 방향은 모름(null)</b> → temi는 돌지 않고 정면부터 살핀다.</li>
 *   <li>{@code no_calib}(앞뒤가 뒤집힐 수 있음)도 방향을 쓰지 않는다 — 180° 반대로 도는 것보다 안전.</li>
 * </ul>
 */
public final class CrySignal {

    public static final String SCHEMA = "kinder.cry.v2";
    /** 명세의 doa_min_conf 기본값 */
    public static final float MIN_DIRECTION_CONF = 0.35f;
    /** 이 경고가 있으면 방향을 믿지 않는다 (명세 9장 '돌리지 않음' + no_calib) */
    static final Set<String> NO_TURN_WARNINGS = new HashSet<>(Arrays.asList(
            "low_conf", "tau_impossible", "polarity", "clipped", "packet_loss", "no_orient", "wide_peak", "no_calib"));
    private static final int REMEMBER_IDS = 50;

    /** 분석기가 보낸 값 (빠진 값은 null) */
    public static final class Reading {
        public boolean crying;
        @Nullable public String eventId;
        @Nullable public String phase;
        public boolean cry;
        @Nullable public Float cryScore;
        @Nullable public Float theta;
        @Nullable public Float turnBy;
        @Nullable public Float conf;
        public List<String> warn = java.util.Collections.emptyList();
    }

    /** 받아들인 울음 */
    public static final class Decision {
        public final String eventId;
        /** temi turnBy 기준(+왼쪽). 믿을 수 없으면 null */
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

    /** 새 울음이면 Decision, 아니면 null. 같은 event_id는 한 번만 받는다 */
    @Nullable
    public Decision accept(Reading r) {
        if (!r.crying || !r.cry || r.eventId == null || r.eventId.isEmpty()) return null;
        if (!"final".equals(r.phase) && !"track".equals(r.phase)) return null;
        if (seen.contains(r.eventId)) return null;
        remember(r.eventId);

        String why = noTurnReason(r);
        Float dir = null;
        if (why == null) {
            dir = r.turnBy != null ? r.turnBy : (r.theta != null ? -r.theta : null);
            if (dir == null) why = "방향 값 없음";
        }
        return new Decision(r.eventId, dir, r.cryScore, why);
    }

    @Nullable
    static String noTurnReason(Reading r) {
        for (String w : r.warn) {
            if (NO_TURN_WARNINGS.contains(w)) return "경고 " + w;
        }
        if (r.conf == null) return "방향 신뢰도 없음";
        if (r.conf < MIN_DIRECTION_CONF) return "방향 신뢰도 낮음";
        return null;
    }

    private void remember(String id) {
        seen.add(id);
        seenOrder.addLast(id);
        while (seenOrder.size() > REMEMBER_IDS) seen.remove(seenOrder.removeFirst());
    }

}
