package com.damum.daycaretemi.ai;

/**
 * 선생님 AI 실행 단계를 화면에 보일 한국어로 바꾼다 (도구 이름 → 한국어). Android 의존 없음 → verification/에서 시험.
 * <p>새 도구가 서버에 추가되면 {@link #describe}에 한 줄 추가한다. 모르는 도구는 이름 그대로 보인다.
 */
public final class TeacherSteps {

    private TeacherSteps() {}

    /** 단계 설명. 예: "식탁으로 이동", "말하기: “간식 시간이에요”" */
    public static String describe(TeacherStep s) {
        switch (s.name) {
            case "get_locations": return "갈 수 있는 장소 확인";
            case "go_to": return withRo(s.arg("location")) + " 이동";
            case "speak": return "말하기: “" + s.arg("text") + "”";
            case "stop": return "멈추기";
            case "start_game": return "게임 시작: " + s.arg("name");
            case "start_delivery": {
                String kind = "snack".equals(s.arg("kind")) ? "간식" : "meal".equals(s.arg("kind")) ? "식판" : "배식";
                String who = !s.arg("tables").isEmpty() ? s.arg("tables")
                        : !s.arg("count").isEmpty() ? "총 " + s.arg("count") + "명" : s.arg("targets");
                return kind + " 배식 준비" + (who.isEmpty() ? "" : " (" + who + ")");
            }
            case "get_child_info": return "원아 정보 확인: " + s.arg("name");
            case "get_events": return "기록 확인";
            // 부모 메시지 초안은 내용을 보이지 않는다: 교사 앱에서 승인할 때 확인
            case "draft_parent_message": return "부모님 메시지 초안 작성" + (s.arg("child").isEmpty() ? "" : " (" + s.arg("child") + ")");
            case "draft_incident_report": return "사고 보고서 초안 작성";
            default: return s.name;
        }
    }

    /** 단계 결과 한 줄. 예: "이동 중…", "완료", "실패 — …", "교사 앱 승인 대기" */
    public static String status(TeacherStep s) {
        if (!s.ok) return "실패 — " + shorten(s.error == null ? "" : s.error, 80);
        if ("draft_parent_message".equals(s.name)) return "교사 앱 승인 대기";
        if ("draft_incident_report".equals(s.name)) return "초안 저장 (교사 앱에서 확인)";
        if (s.jobId != null && "start_delivery".equals(s.name)) return deliveryStatus(s);
        if (s.jobId != null) {
            String label = jobStatusLabel(s.name, s.jobStatus);
            if (("failed".equals(s.jobStatus) || "rejected".equals(s.jobStatus))
                    && s.jobMessage != null && !s.jobMessage.isEmpty()) {
                label += " — " + shorten(s.jobMessage, 60);
            }
            return label;
        }
        return "완료";
    }

    /**
     * 로봇 작업이 끝났을 때 답변 아래에 덧붙일 한 줄. 예: "놀이방 도착", "말하기 끝", "놀이방으로 이동 — 실패 — …".
     * 아직 안 끝났거나 로봇 작업이 아니면 null.
     */
    public static String resultLine(TeacherStep s) {
        if (s.jobId == null || !isJobFinal(s.jobStatus)) return null;
        if ("completed".equals(s.jobStatus) && "start_delivery".equals(s.name)) {
            return "배식 완료" + (s.servedTotal >= 0 && s.totalCount >= 0 ? " " + s.servedTotal + " / " + s.totalCount + "명" : "")
                    + (s.skippedTables == null || s.skippedTables.isEmpty() ? "" : " (건너뛴 식탁: " + s.skippedTables + ")");
        }
        if ("completed".equals(s.jobStatus)) {
            switch (s.name) {
                case "go_to": return s.arg("location") + " 도착";
                case "speak": return "말하기 끝";
                case "stop": return "멈췄어요";
                default: return describe(s) + " 완료";
            }
        }
        return describe(s) + " — " + status(s);
    }

    /** 배식 작업: 확인 대기 → 배식 중(식탁 n/N) → 완료 / 취소·실패 */
    static String deliveryStatus(TeacherStep s) {
        String st = s.jobStatus;
        if ("sent".equals(st) || st == null) return "temi에 보내는 중…";
        if ("acked".equals(st)) {
            if ("serving".equals(s.progressStatus)) {
                String table = s.progressIndex >= 0 && s.progressTables > 0
                        ? "식탁 " + (s.progressIndex + 1) + "/" + s.progressTables : "";
                String count = s.servedTotal >= 0 && s.totalCount > 0 ? s.servedTotal + "/" + s.totalCount + "명" : "";
                String inner = table + (!table.isEmpty() && !count.isEmpty() ? " · " : "") + count;
                return "배식 중" + (inner.isEmpty() ? "…" : " (" + inner + ")");
            }
            return "temi 화면에서 '시작'을 눌러 주세요";
        }
        if ("completed".equals(st)) {
            return "완료" + (s.servedTotal >= 0 && s.totalCount >= 0 ? " " + s.servedTotal + "/" + s.totalCount + "명" : "");
        }
        String label = "rejected".equals(st) ? "취소됨" : jobStatusLabel(s.name, st);
        return label + (s.jobMessage == null || s.jobMessage.isEmpty() ? "" : " — " + shorten(s.jobMessage, 60));
    }

    /** 결과 종류: 화면 색 고르기용 */
    public enum Tone { OK, WAIT, BAD }

    public static Tone tone(TeacherStep s) {
        if (!s.ok) return Tone.BAD;
        if ("draft_parent_message".equals(s.name)) return Tone.WAIT;
        if (s.jobId == null) return Tone.OK;
        if ("completed".equals(s.jobStatus)) return Tone.OK;
        if (isJobFinal(s.jobStatus)) return Tone.BAD;
        return Tone.WAIT;
    }

    /** 로봇 작업 상태 → 한국어 */
    public static String jobStatusLabel(String action, String status) {
        if (status == null) return "보내는 중…";
        switch (status) {
            case "sent": return "temi에 보내는 중…";
            case "acked": return "go_to".equals(action) ? "이동 중…" : "speak".equals(action) ? "말하는 중…" : "실행 중…";
            case "completed": return "go_to".equals(action) ? "도착" : "완료";
            case "failed": return "실패";
            case "rejected": return "취소됨";
            case "ack_timeout": return "temi 응답 없음";
            case "timeout": return "시간 초과";
            case "disconnected": return "temi 연결 끊김";
            default: return status;
        }
    }

    /** 더 기다릴 필요 없는 작업 상태인지 */
    public static boolean isJobFinal(String status) {
        return status != null && !"sent".equals(status) && !"acked".equals(status);
    }

    /** "식탁" → "식탁으로", "교사실" → "교사실로", "놀이방" → "놀이방으로", "a" → "a(으)로" */
    static String withRo(String place) {
        if (place == null || place.isEmpty()) return "(장소 없음)";
        char last = place.charAt(place.length() - 1);
        if (last < 0xAC00 || last > 0xD7A3) return place + "(으)로";
        int jong = (last - 0xAC00) % 28;
        return place + (jong == 0 || jong == 8 ? "로" : "으로");   // 받침 없음·ㄹ받침 → 로
    }

    static String shorten(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
