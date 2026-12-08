package com.damum.daycaretemi.server;

import com.damum.daycaretemi.BuildConfig;

import java.security.MessageDigest;
import java.util.regex.Pattern;

/**
 * temi 화면 '선생님 AI'(AI 모드) 설정. local.properties → BuildConfig.
 * <ul>
 *   <li>{@code agent.teacherApiKey}: 서버 temi_teacher 역할 키 (/agent/teacher, /robot/stop, /robot/jobs 조회만)</li>
 *   <li>{@code ai.teacherPin}: 화면 잠금 PIN (숫자 4~8자리)</li>
 * </ul>
 * 서버 주소·장치 ID는 {@link ServerConfig}와 같다. 키·PIN은 로그·화면에 그대로 출력하지 말 것.
 */
public final class TeacherConfig {

    private static final Pattern PIN = Pattern.compile("[0-9]{4,8}");

    /** temi_teacher 역할 키 */
    static final String API_KEY = BuildConfig.AGENT_TEACHER_API_KEY;
    private static final String PIN_VALUE = BuildConfig.TEACHER_PIN;

    private TeacherConfig() {}

    /** 서버 요청 설정 문제 (화면 표시용), 없으면 null */
    public static String problem() {
        String url = ServerConfig.urlProblem();
        if (url != null) return url;
        if (API_KEY.isEmpty()) return "local.properties에 agent.teacherApiKey가 없습니다.";
        if (API_KEY.equals(ServerConfig.API_KEY)) return "agent.teacherApiKey가 temi 키(agent.apiKey)와 같습니다. 서버의 TEMI_TEACHER_API_KEY 값을 넣으세요.";
        return null;
    }

    /** PIN 설정 문제, 없으면 null */
    public static String pinProblem() {
        if (PIN_VALUE.isEmpty()) return "local.properties에 ai.teacherPin이 없어 선생님 AI를 열 수 없습니다.";
        if (!PIN.matcher(PIN_VALUE).matches()) return "ai.teacherPin은 숫자 4~8자리여야 합니다.";
        return null;
    }

    /** 입력한 PIN이 맞는지 (설정이 잘못됐으면 항상 false). 길이와 상관없이 같은 시간에 비교 */
    public static boolean checkPin(String entered) {
        if (pinProblem() != null || entered == null) return false;
        return MessageDigest.isEqual(entered.getBytes(), PIN_VALUE.getBytes());
    }
}
