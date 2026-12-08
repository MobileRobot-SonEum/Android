package com.damum.daycaretemi.cleanup;

/**
 * 장난감 정리 게임의 순수 Java 상태 관리.
 * 카메라가 추정한 '빈 회색 바닥의 노출 비율'만 사용하며 장난감 개수는 판정하지 않는다.
 */
public final class CleanupGameEngine {
    public enum Stage { EMPTY_REFERENCE, TOYS_REFERENCE, CLEANING, DONE, MANUAL_DONE }
    public enum Verdict { INVALID, INCOMPLETE, COMPLETE }

    public static final float MIN_EMPTY_COVERAGE = 0.90f;
    public static final float MIN_START_DIFFERENCE = 0.07f;
    public static final int SUCCESS_PERCENT = 60;

    private Stage stage = Stage.EMPTY_REFERENCE;
    private float emptyCoverage = -1f;
    private float toysCoverage = -1f;
    private int attempts = 0;
    private int lastProgress = -1;

    public Stage getStage() { return stage; }
    public int getAttempts() { return attempts; }
    public int getLastProgress() { return lastProgress; }
    public float getEmptyCoverage() { return emptyCoverage; }
    public float getToysCoverage() { return toysCoverage; }

    public boolean setEmptyReference(float fraction) {
        if (stage != Stage.EMPTY_REFERENCE || !valid(fraction)
                || fraction < MIN_EMPTY_COVERAGE) return false;
        emptyCoverage = fraction;
        stage = Stage.TOYS_REFERENCE;
        return true;
    }

    public boolean setToysReference(float fraction) {
        if (stage != Stage.TOYS_REFERENCE || !valid(fraction)
                || emptyCoverage - fraction < MIN_START_DIFFERENCE) return false;
        toysCoverage = fraction;
        stage = Stage.CLEANING;
        return true;
    }

    public Verdict evaluate(float fraction) {
        if (stage != Stage.CLEANING || !valid(fraction)
                || emptyCoverage - toysCoverage < MIN_START_DIFFERENCE
                // 카메라 위치나 조명이 바뀌는 등 측정값이 기준보다 비정상적으로 커진 경우
                || fraction > emptyCoverage + 0.06f) return Verdict.INVALID;

        float p = (fraction - toysCoverage) / (emptyCoverage - toysCoverage) * 100f;
        lastProgress = Math.max(0, Math.min(100, Math.round(p)));
        attempts++;
        // '정리 전후 개선량'과 '일정한 바닥 노출률' 두 조건을 모두 요구한다.
        if (lastProgress >= SUCCESS_PERCENT && fraction >= emptyCoverage * 0.55f) {
            stage = Stage.DONE;
            return Verdict.COMPLETE;
        }
        return Verdict.INCOMPLETE;
    }

    public void startManualMode() {
        if (stage == Stage.DONE || stage == Stage.MANUAL_DONE) return;
        emptyCoverage = -1f;
        toysCoverage = -1f;
        lastProgress = -1;
        stage = Stage.CLEANING;
    }

    public boolean isManualMode() { return stage == Stage.CLEANING && emptyCoverage < 0f; }

    public boolean finishManually() {
        if (stage != Stage.CLEANING && stage != Stage.TOYS_REFERENCE) return false;
        stage = Stage.MANUAL_DONE;
        lastProgress = -1; // 수동 확인을 카메라로 측정한 결과처럼 표시하지 않는다.
        return true;
    }

    /** 카메라 위치를 바꾸지 않았다면 빈 바닥 기준을 재사용한다. */
    public void againWithSameCameraPosition() {
        toysCoverage = -1f;
        lastProgress = -1;
        attempts = 0;
        stage = emptyCoverage >= MIN_EMPTY_COVERAGE ? Stage.TOYS_REFERENCE : Stage.EMPTY_REFERENCE;
    }

    /** 카메라의 위치/각도나 바닥 촬영 위치를 바꾸면 반드시 빈 바닥부터 새로 기준을 잡는다. */
    public void restartCalibration() {
        emptyCoverage = -1f;
        againWithSameCameraPosition();
    }

    private static boolean valid(float f) { return !Float.isNaN(f) && !Float.isInfinite(f) && f >= 0f && f <= 1f; }
}
