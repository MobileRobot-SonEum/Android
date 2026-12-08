import com.damum.daycaretemi.ai.TeacherStep;
import com.damum.daycaretemi.ai.TeacherSteps;
import java.util.*;

/** 선생님 AI 단계 표시 규칙 (도구 이름 → 한국어, 로봇 작업 상태, 부모 메시지 초안 내용 숨김) */
public class AiModeScenarios {
    private static void eq(Object want, Object got, String what) {
        if (!Objects.equals(want, got)) throw new AssertionError(what + ": want <" + want + "> got <" + got + ">");
    }
    private static void ok(boolean c, String what) {
        if (!c) throw new AssertionError(what);
    }
    private static Map<String, String> args(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    public static void main(String[] a) {
        // 장소 조사: 받침 있음 → 으로, 받침 없음·ㄹ받침 → 로, 한글 아님 → (으)로
        eq("식탁으로 이동", TeacherSteps.describe(new TeacherStep("go_to", args("location", "식탁"), true, null, "j1")), "go_to 식탁");
        eq("교사실로 이동", TeacherSteps.describe(new TeacherStep("go_to", args("location", "교사실"), true, null, "j1")), "go_to 교사실");
        eq("놀이방으로 이동", TeacherSteps.describe(new TeacherStep("go_to", args("location", "놀이방"), true, null, "j1")), "go_to 놀이방");
        eq("현관으로 이동", TeacherSteps.describe(new TeacherStep("go_to", args("location", "현관"), true, null, "j1")), "go_to 현관");
        eq("충전기로 이동", TeacherSteps.describe(new TeacherStep("go_to", args("location", "충전기"), true, null, "j1")), "go_to 충전기");
        eq("home base(으)로 이동", TeacherSteps.describe(new TeacherStep("go_to", args("location", "home base"), true, null, "j1")), "go_to 영문");

        // 로봇 작업 상태 흐름: sent → acked(이동 중) → completed(도착)
        TeacherStep go = new TeacherStep("go_to", args("location", "식당"), true, null, "j1");
        ok(go.waitingForJob(), "처음엔 결과 대기");
        eq("temi에 보내는 중…", TeacherSteps.status(go), "sent");
        go.jobStatus = "acked";
        eq("이동 중…", TeacherSteps.status(go), "acked");
        eq(TeacherSteps.Tone.WAIT, TeacherSteps.tone(go), "acked tone");
        go.jobStatus = "completed";
        eq("도착", TeacherSteps.status(go), "completed");
        eq(TeacherSteps.Tone.OK, TeacherSteps.tone(go), "completed tone");
        ok(!go.waitingForJob(), "끝나면 대기 아님");

        TeacherStep sp = new TeacherStep("speak", args("text", "간식 시간이에요"), true, null, "j2");
        eq("말하기: “간식 시간이에요”", TeacherSteps.describe(sp), "speak");
        sp.jobStatus = "acked";
        eq("말하는 중…", TeacherSteps.status(sp), "speak acked");
        sp.jobStatus = "rejected";
        sp.jobMessage = "앞 명령 실패로 취소";
        eq("취소됨 — 앞 명령 실패로 취소", TeacherSteps.status(sp), "rejected with message");
        eq(TeacherSteps.Tone.BAD, TeacherSteps.tone(sp), "rejected tone");
        for (String s : new String[]{"failed", "rejected", "ack_timeout", "timeout", "disconnected", "completed"})
            ok(TeacherSteps.isJobFinal(s), s + " final");
        ok(!TeacherSteps.isJobFinal("sent") && !TeacherSteps.isJobFinal("acked") && !TeacherSteps.isJobFinal(null), "not final");

        // 서버 도구 실패 (목록 밖 장소 등)
        TeacherStep bad = new TeacherStep("go_to", args("location", "우주"), false, "목록에 없는 장소입니다: 우주. 이동하지 않았습니다.", null);
        ok(TeacherSteps.status(bad).startsWith("실패 — 목록에 없는 장소"), "tool failure");
        ok(!bad.waitingForJob(), "실패는 대기 아님");

        // 부모 메시지 초안: 내용(text)을 보이지 않고 승인 대기만
        TeacherStep draft = new TeacherStep("draft_parent_message", args("child", "다솜", "text", "비밀 내용"), true, null, null);
        eq("부모님 메시지 초안 작성 (다솜)", TeacherSteps.describe(draft), "draft describe");
        ok(!TeacherSteps.describe(draft).contains("비밀"), "draft text hidden");
        eq("교사 앱 승인 대기", TeacherSteps.status(draft), "draft status");

        // 작업 없는 정보 도구, 모르는 도구
        eq("완료", TeacherSteps.status(new TeacherStep("get_events", args(), true, null, null)), "info done");
        eq("기록 확인", TeacherSteps.describe(new TeacherStep("get_events", args(), true, null, null)), "get_events");
        eq("new_tool", TeacherSteps.describe(new TeacherStep("new_tool", args(), true, null, null)), "unknown tool");
        eq("간식 배식 준비 (햇살반)", TeacherSteps.describe(new TeacherStep("start_delivery",
                args("kind", "snack", "targets", "햇살반"), true, null, "j3")), "delivery");
        // 로봇 작업 결과 한 줄 (답변 아래)
        TeacherStep g = new TeacherStep("go_to", args("location", "놀이방"), true, null, "j9");
        eq(null, TeacherSteps.resultLine(g), "아직 진행 중이면 없음");
        g.jobStatus = "acked";
        eq(null, TeacherSteps.resultLine(g), "acked도 없음");
        g.jobStatus = "completed";
        eq("놀이방 도착", TeacherSteps.resultLine(g), "도착 줄");
        TeacherStep sp2 = new TeacherStep("speak", args("text", "안녕"), true, null, "j10");
        sp2.jobStatus = "completed";
        eq("말하기 끝", TeacherSteps.resultLine(sp2), "말하기 끝");
        TeacherStep gf = new TeacherStep("go_to", args("location", "식당"), true, null, "j11");
        gf.jobStatus = "failed";
        gf.jobMessage = "이동 실패";
        eq("식당으로 이동 — 실패 — 이동 실패", TeacherSteps.resultLine(gf), "실패 줄");
        eq(null, TeacherSteps.resultLine(new TeacherStep("get_events", args(), true, null, null)), "로봇 작업 아님");
        // 배식 작업: 확인 대기 → 배식 중 → 완료 요약
        TeacherStep d = new TeacherStep("start_delivery", args("kind", "snack", "count", "5"), true, null, "j20");
        eq("간식 배식 준비 (총 5명)", TeacherSteps.describe(d), "delivery describe count");
        eq("식판 배식 준비 (식탁1 3명, 식탁2 2명)", TeacherSteps.describe(new TeacherStep("start_delivery",
                args("kind", "meal", "tables", "식탁1 3명, 식탁2 2명"), true, null, "j21")), "delivery describe tables");
        d.jobStatus = "acked";
        eq("temi 화면에서 '시작'을 눌러 주세요", TeacherSteps.status(d), "waiting before progress");
        d.progressStatus = "waiting_confirm";
        eq("temi 화면에서 '시작'을 눌러 주세요", TeacherSteps.status(d), "waiting_confirm");
        eq(TeacherSteps.Tone.WAIT, TeacherSteps.tone(d), "waiting tone");
        d.progressStatus = "serving"; d.progressIndex = 1; d.progressTables = 3; d.servedTotal = 2; d.totalCount = 5;
        eq("배식 중 (식탁 2/3 · 2/5명)", TeacherSteps.status(d), "serving");
        eq(null, TeacherSteps.resultLine(d), "no result line while serving");
        d.jobStatus = "completed"; d.servedTotal = 4; d.skippedTables = "식탁2";
        eq("완료 4/5명", TeacherSteps.status(d), "completed status");
        eq("배식 완료 4 / 5명 (건너뛴 식탁: 식탁2)", TeacherSteps.resultLine(d), "completed line");
        TeacherStep dr = new TeacherStep("start_delivery", args("kind", "snack"), true, null, "j22");
        dr.jobStatus = "rejected"; dr.jobMessage = "선생님이 취소함";
        eq("취소됨 — 선생님이 취소함", TeacherSteps.status(dr), "cancelled");
        System.out.println("AiModeScenarios OK");
    }
}
