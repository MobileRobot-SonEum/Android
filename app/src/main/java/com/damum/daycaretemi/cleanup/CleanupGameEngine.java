package com.damum.daycaretemi.cleanup;

/**
 * 사진 한 번으로 회색 바닥에 눈에 띄는 물체가 얼마나 남아 있는지 대략 확인하는 게임.
 * '보이는 바닥 비율'은 정리 전후 진척률이 아니며 실제 물체 수를 세지 않는다.
 */
public final class CleanupGameEngine {
    public enum Stage { READY, CLEANING, DONE, MANUAL_DONE }
    public enum Verdict { INVALID, INCOMPLETE, COMPLETE }
    public static final int SUCCESS_FLOOR_VISIBLE_PERCENT = 75;
    private Stage stage = Stage.READY;
    private int lastFloorVisiblePercent = -1;
    private int attempts = 0;
    private boolean manualMode = false;

    public Stage getStage() { return stage; }
    public int getLastFloorVisiblePercent() { return lastFloorVisiblePercent; }
    public int getAttempts() { return attempts; }
    public boolean isManualMode() { return stage == Stage.CLEANING && manualMode; }

    public boolean begin() {
        if (stage != Stage.READY) return false;
        stage = Stage.CLEANING;
        return true;
    }

    public Verdict evaluate(float visibleFraction) {
        if (stage != Stage.CLEANING || manualMode || Float.isNaN(visibleFraction)
                || Float.isInfinite(visibleFraction) || visibleFraction < 0f || visibleFraction > 1f)
            return Verdict.INVALID;
        lastFloorVisiblePercent = Math.round(visibleFraction * 100f);
        attempts++;
        if (lastFloorVisiblePercent >= SUCCESS_FLOOR_VISIBLE_PERCENT) {
            stage = Stage.DONE;
            return Verdict.COMPLETE;
        }
        return Verdict.INCOMPLETE;
    }

    public void startManualMode() {
        if (stage == Stage.DONE || stage == Stage.MANUAL_DONE) return;
        stage = Stage.CLEANING;
        manualMode = true;
        lastFloorVisiblePercent = -1;
    }

    public boolean finishManually() {
        if (stage != Stage.CLEANING) return false;
        stage = Stage.MANUAL_DONE;
        lastFloorVisiblePercent = -1;
        return true;
    }

    public void restart() {
        stage = Stage.READY;
        manualMode = false;
        attempts = 0;
        lastFloorVisiblePercent = -1;
    }
}
