package com.damum.daycaretemi.server;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;

import com.damum.daycaretemi.BuildConfig;
import com.damum.daycaretemi.safety.CryResponseSession;
import com.damum.daycaretemi.safety.SafetyEvent;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * 울음 사건 기록 → 에이전트 서버 {@code POST /events} (rule_engine 역할 키, Server/docs/events.md).
 * 해제(resolved)되면 서버가 사고 보고서 초안과 부모 알림 초안(교사 승인 대기)을 만든다.
 * <p><b>현장 대응과 무관:</b> 실패해도 알람 흐름은 멈추지 않는다. 네트워크 오류·5xx는 같은 event_id로 몇 번 다시 보낸다(서버가 중복 저장 안 함).
 * 아이 이름·영상·좌표는 보내지 않는다.
 */
public final class EventReporter implements CryResponseSession.Reporter {

    private static final String TAG = "EventReporter";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final long[] RETRY_DELAYS_MS = {5_000, 15_000, 60_000};
    static final String RESOLVED_BY = "temi 화면 확인 버튼";

    private final Context app;
    private final String key = BuildConfig.AGENT_RULE_ENGINE_API_KEY.trim();
    private final Handler main = new Handler(Looper.getMainLooper());

    public EventReporter(Context context) {
        this.app = context.getApplicationContext();
    }

    /** 설정 문제 설명, 없으면 null (이 경우 기록을 보내지 않는다) */
    public String problem() {
        String url = ServerConfig.urlProblem();
        if (url != null) return url;
        if (key.isEmpty()) return "agent.ruleEngineApiKey 없음";
        return null;
    }

    @Override public void detected(String incidentId, SafetyEvent e) {
        JSONObject o = base(incidentId, "detected", e.timestampMs);
        try {
            if (e.confidence != null) o.put("confidence", (double) e.confidence);
            o.put("source", sourceName(e.source));
            if (e.directionDeg != null) o.put("note", String.format(Locale.ROOT, "소리 방향 %+.0f° (temi 정면 기준, +는 왼쪽)", e.directionDeg));
        } catch (JSONException ignored) { }
        send(o);
    }

    @Override public void alerted(String incidentId, long timeMs, boolean childConfirmed) {
        JSONObject o = base(incidentId, "alerted", timeMs);
        try {
            o.put("alert_channels", new JSONArray().put("temi_speaker").put("temi_screen"));
            o.put("note", childConfirmed ? "temi 카메라로 우는 모습 확인 후 다가가 안부를 물음"
                    : "temi 카메라로 우는 모습을 확인하지 못함");
        } catch (JSONException ignored) { }
        send(o);
    }

    @Override public void resolved(String incidentId, long timeMs) {
        JSONObject o = base(incidentId, "resolved", timeMs);
        try {
            o.put("resolved_at", iso(timeMs));
            o.put("resolved_by", RESOLVED_BY);
            o.put("resolution_method", "app");
        } catch (JSONException ignored) { }
        send(o);
    }

    private JSONObject base(String incidentId, String phase, long timeMs) {
        JSONObject o = new JSONObject();
        try {
            o.put("event_id", UUID.randomUUID().toString());
            o.put("incident_id", incidentId);
            o.put("type", "cry");
            o.put("phase", phase);
            o.put("timestamp", iso(timeMs));
        } catch (JSONException ignored) { }
        return o;
    }

    private void send(JSONObject body) {
        String why = problem();
        if (why != null) {
            Log.i(TAG, "사건 기록 안 보냄: " + why);
            return;
        }
        attempt(body.toString(), body.optString("phase"), 0);
    }

    private void attempt(String json, String phase, int tryIndex) {
        OkHttpClient client;
        try {
            client = TrustedHttp.get(app);
        } catch (IllegalStateException e) {
            Log.w(TAG, "TLS 설정 실패로 기록 못 보냄");
            return;
        }
        Request req = new Request.Builder()
                .url(ServerConfig.BASE_URL + "/events")
                .header("X-API-Key", key)
                .post(RequestBody.create(json, JSON))
                .build();
        client.newCall(req).enqueue(new Callback() {
            @Override public void onFailure(@NonNull Call call, @NonNull IOException e) {
                retry(json, phase, tryIndex, e.getClass().getSimpleName());
            }

            @Override public void onResponse(@NonNull Call call, @NonNull Response r) {
                int code = r.code();
                r.close();
                if (code >= 200 && code < 300) {
                    Log.i(TAG, "사건 기록 " + phase + " → " + code);
                } else if (code >= 500) {
                    retry(json, phase, tryIndex, "HTTP " + code);
                } else {
                    Log.w(TAG, "사건 기록 거부 " + phase + " → HTTP " + code);   // 401/403/422: 다시 보내도 같음
                }
            }
        });
    }

    private void retry(String json, String phase, int tryIndex, String why) {
        if (tryIndex >= RETRY_DELAYS_MS.length) {
            Log.w(TAG, "사건 기록 포기 " + phase + ": " + why);
            return;
        }
        Log.w(TAG, "사건 기록 재시도 예정 " + phase + ": " + why);
        main.postDelayed(() -> attempt(json, phase, tryIndex + 1), RETRY_DELAYS_MS[tryIndex]);
    }

    private static String sourceName(SafetyEvent.Source s) {
        switch (s) {
            case SOUND: return "mic_array_doa:laptop";
            case DEV_PANEL: return "dev_panel";
            default: return s.name().toLowerCase(Locale.ROOT);
        }
    }

    /** 2026-12-15T11:52:03+09:00 (Android 6에서 쓸 수 있는 ZZZZZ) */
    static String iso(long ms) {
        return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZZZZZ", Locale.ROOT).format(new Date(ms));
    }
}
