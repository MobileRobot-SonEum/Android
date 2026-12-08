package com.damum.daycaretemi.cleanup;

/**
 * 강의실 시연용 기본 공간 정보.
 *
 * 주의: 10×10 m는 강의실의 대략적인 크기이며, 카메라로 100㎡ 전체를 검사한다는 뜻이 아니다.
 * 카메라 점수는 로봇 앞의 좁은 바닥 구역에만 적용된다.
 * 빈 바닥 기준 촬영은 하지 않지만, 중앙 네모에 회색 바닥이 충분히 보이도록 맞춰야 한다.
 */
public final class CleanupAreaConfig {
    private CleanupAreaConfig() { }
    public static final float ROOM_WIDTH_METERS = 10.0f;
    public static final float ROOM_LENGTH_METERS = 10.0f;
    public static final float FLOOR_ZONE_WIDTH_METERS = 1.0f;
    public static final float FLOOR_ZONE_LENGTH_METERS = 1.0f;

    public static String roomDescription() {
        return "강의실 약 10m × 10m · 회색 바닥 정리 구역 약 1m × 1m";
    }

    public static String detectionScope() {
        return "카메라는 강의실 전체가 아니라 화면 중앙의 회색 바닥과 눈에 띄는 물체를 대략 구별합니다.";
    }
}
