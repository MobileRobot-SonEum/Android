package com.damum.daycaretemi.ai;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 선생님 AI가 실행한 도구 하나 (서버 응답 trace의 type=tool 항목). Android 의존 없음 → verification/에서 시험.
 * 로봇 동작이면 {@link #jobId}로 /robot/jobs/{id}를 조회해 {@link #jobStatus}를 갱신한다.
 */
public final class TeacherStep {

    /** 도구 이름 (go_to, speak, draft_parent_message …) */
    public final String name;
    /** 도구 인자 (문자열로 바꾼 값. 목록은 ", "로 이음) */
    public final Map<String, String> args;
    /** 서버에서 도구 실행이 성공했는지 (로봇 동작은 '명령 전달'까지) */
    public final boolean ok;
    /** 실패 이유 (ok=false일 때) */
    public final String error;
    /** 로봇 동작 작업 ID (ControlExecutor: status=started). 없으면 null */
    public final String jobId;

    /** 로봇 작업 상태: sent / acked / completed / failed / rejected / ack_timeout / timeout / disconnected. 메인 스레드에서만 바꿈 */
    public String jobStatus;
    /** 로봇 작업이 실패했을 때 temi가 보낸 이유 (있으면) */
    public String jobMessage;

    // 배식처럼 오래 걸리는 작업의 중간 상태 (/robot/jobs의 progress) — 메인 스레드에서만 바꿈
    /** waiting_confirm / serving / null */
    public String progressStatus;
    /** 지금 식탁 번호(0부터)·식탁 수. 모르면 -1 */
    public int progressIndex = -1, progressTables = -1;
    /** 받은 수·전체 인원 (progress 또는 결과). 모르면 -1 */
    public int servedTotal = -1, totalCount = -1;
    /** 결과: 건너뛴 식탁 이름들 (", "로 이음). 없으면 null */
    public String skippedTables;

    public TeacherStep(String name, Map<String, String> args, boolean ok, String error, String jobId) {
        this.name = name == null ? "" : name;
        this.args = args == null ? Collections.emptyMap() : Collections.unmodifiableMap(new LinkedHashMap<>(args));
        this.ok = ok;
        this.error = error;
        this.jobId = jobId;
        this.jobStatus = jobId == null ? null : "sent";
    }

    public String arg(String key) {
        String v = args.get(key);
        return v == null ? "" : v;
    }

    /** 로봇 작업 결과를 아직 기다리는지 */
    public boolean waitingForJob() {
        return jobId != null && !TeacherSteps.isJobFinal(jobStatus);
    }
}
