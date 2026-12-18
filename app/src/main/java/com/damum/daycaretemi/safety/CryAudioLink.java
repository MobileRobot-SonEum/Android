package com.damum.daycaretemi.safety;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.damum.daycaretemi.BuildConfig;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/**
 * 팀원 SoundSense(울음 방향 인식, {@code kinder.cry.v2}, SoundSense/docs/소리_API_명세.md) → temi.
 * 새 울음이면 {@link SafetyEventBus}에 올린다. SoundSense는 센서일 뿐 로봇을 돌리지 않는다 — 회전부터 알람까지는
 * temi 앱({@link CryResponseSession})이 한다. 판단 규칙은 {@link CrySignal}.
 *
 * <p>{@code cry.serverUrl}의 앞부분으로 방식이 정해진다. 두 방식 모두 메시지 모양은 같다(명세 4장).
 * <ul>
 *   <li>{@code ws://<노트북>:8081/ws/cry} — 실시간(기본). 붙자마자 현재 상태 1번, 이후 울음 확정·끊김 때 받는다.
 *       ping 10초, 끊기면 3초부터 2배씩 최대 30초 간격으로 다시 붙는다. temi는 아무것도 보내지 않는다.</li>
 *   <li>{@code http://<노트북>:8080} — {@code GET /api/cry} 1초 폴링(명세 5장, 같은 랜).</li>
 * </ul>
 */
public final class CryAudioLink {

    private static final String TAG = "CryAudioLink";
    private static final long POLL_MS = 1_000;
    private static final long MAX_POLL_MS = 10_000;
    private static final long FIRST_RECONNECT_MS = 3_000;
    private static final long MAX_RECONNECT_MS = 30_000;

    private final String url = BuildConfig.CRY_SERVER_URL.trim();
    private final boolean push = url.startsWith("ws://") || url.startsWith("wss://");
    private final Handler main = new Handler(Looper.getMainLooper());
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(push ? 0 : 2, TimeUnit.SECONDS)
            .pingInterval(push ? 10 : 0, TimeUnit.SECONDS)
            .build();
    private final CrySignal signal = new CrySignal();

    private boolean started;
    private volatile String state = "시작 전";

    // WebSocket
    private long reconnectMs = FIRST_RECONNECT_MS;
    private final Runnable connect = this::connect;

    // 폴링
    private boolean inFlight;
    private int failures;
    private final Runnable poll = this::poll;

    /** 설정 문제 설명, 없으면 null */
    public String problem() {
        if (url.isEmpty()) return "cry.serverUrl 없음";
        if (!push && !url.startsWith("http://") && !url.startsWith("https://"))
            return "cry.serverUrl은 ws://노트북:8081/ws/cry 또는 http://노트북:8080";
        return null;
    }

    /** 화면 표시용 연결 상태 */
    public String state() {
        return (push ? "[WebSocket] " : "[폴링] ") + state;
    }

    public void start() {
        if (started) return;
        started = true;
        String why = problem();
        if (why != null) {
            state = "설정 필요 (" + why + ")";
            Log.i(TAG, state);
            return;
        }
        state = "연결 중";
        main.post(push ? connect : poll);
    }

    // ------------------------------------------------------------------ WebSocket

    private void connect() {
        state = "연결 중";
        client.newWebSocket(new Request.Builder().url(url).build(), new WebSocketListener() {
            @Override public void onOpen(@NonNull WebSocket ws, @NonNull Response response) {
                main.post(() -> {
                    reconnectMs = FIRST_RECONNECT_MS;
                    state = "연결됨";
                    Log.i(TAG, "SoundSense 연결됨 " + url);
                });
            }

            @Override public void onMessage(@NonNull WebSocket ws, @NonNull String text) {
                main.post(() -> handle(text));
            }

            @Override public void onClosing(@NonNull WebSocket ws, int code, @NonNull String reason) {
                ws.close(1000, null);   // 1008 = 경로가 다름 (/ws/cry로 붙어야 함)
            }

            @Override public void onFailure(@NonNull WebSocket ws, @NonNull Throwable t, @Nullable Response r) {
                String why = r != null ? "HTTP " + r.code() : t.getClass().getSimpleName();
                main.post(() -> reconnectLater("연결 실패 " + why));
            }

            @Override public void onClosed(@NonNull WebSocket ws, int code, @NonNull String reason) {
                main.post(() -> reconnectLater("끊김 " + code + (code == 1008 ? " (경로 확인: /ws/cry)" : "")));
            }
        });
    }

    private void reconnectLater(String why) {
        state = why + " — " + (reconnectMs / 1000) + "초 뒤 다시 연결";
        Log.w(TAG, state);
        main.removeCallbacks(connect);
        main.postDelayed(connect, reconnectMs);
        reconnectMs = Math.min(MAX_RECONNECT_MS, reconnectMs * 2);
    }

    // ------------------------------------------------------------------ 폴링

    private void poll() {
        if (inFlight) return;
        inFlight = true;
        String target = url.endsWith("/api/cry") ? url : stripSlash(url) + "/api/cry";
        client.newCall(new Request.Builder().url(target).get().build()).enqueue(new Callback() {
            @Override public void onFailure(@NonNull Call call, @NonNull IOException e) {
                main.post(() -> polled(null, "연결 실패 " + e.getClass().getSimpleName()));
            }

            @Override public void onResponse(@NonNull Call call, @NonNull Response r) {
                String body = null;
                try (ResponseBody b = r.body()) {
                    if (r.isSuccessful() && b != null) body = b.string();
                } catch (IOException ignored) { }
                final String text = body;
                final String err = "HTTP " + r.code();
                main.post(() -> polled(text, err));
            }
        });
    }

    private void polled(@Nullable String body, String error) {
        inFlight = false;
        long delay = POLL_MS;
        if (body != null) {
            failures = 0;
            handle(body);
        } else {
            failures++;
            delay = Math.min(MAX_POLL_MS, POLL_MS * (1L << Math.min(failures, 4)));
            state = error + " — " + (delay / 1000) + "초 뒤 다시";
            if (failures == 1 || failures % 10 == 0) Log.w(TAG, state);
        }
        main.postDelayed(poll, delay);
    }

    // ------------------------------------------------------------------ 공통

    private void handle(String text) {
        CrySignal.Reading r = parse(text);
        if (r == null) {
            state = "메시지 형식이 다름 (" + CrySignal.SCHEMA + " 아님)";
            Log.w(TAG, state + ", " + text.length() + "자");
            return;
        }
        state = "연결됨" + (!CrySignal.audioAlive(r) ? " · ⚠ 마이크 소리 없음"
                : r.crying ? " · 울음 감지 중" : "") + (r.calibrated ? "" : " · 방향 보정 안 됨");
        CrySignal.Decision d = signal.accept(r);
        if (d == null) return;
        Log.i(TAG, "새 울음 " + d.eventId + (d.directionDeg != null
                ? String.format(Locale.ROOT, " → 회전 %+.0f°", d.directionDeg)
                : " (방향 안 씀: " + d.noTurnReason + ")"));
        SafetyEventBus.get().post(SafetyEvent.cry(SafetyEvent.Source.SOUND, d.directionDeg, d.confidence));
    }

    /** 명세 4장 메시지 → Reading. schema가 다르면 null */
    @Nullable
    static CrySignal.Reading parse(String text) {
        try {
            JSONObject o = new JSONObject(text);
            if (!CrySignal.SCHEMA.equals(o.optString("schema"))) return null;
            CrySignal.Reading r = new CrySignal.Reading();
            r.crying = o.optBoolean("crying", false);
            JSONObject sensor = o.optJSONObject("sensor");
            if (sensor != null) {
                r.audioAgeSec = num(sensor, "last_audio_sec");
                r.calibrated = sensor.optBoolean("calibrated", false);
            }
            JSONObject cry = o.optJSONObject("cry");
            if (cry != null) {
                r.hasCry = true;
                r.eventId = str(cry, "event_id");
                r.phase = str(cry, "phase");
                r.score = num(cry, "score");
                r.theta = num(cry, "theta");
                r.conf = num(cry, "conf");
                JSONArray w = cry.optJSONArray("warn");
                if (w != null) {
                    List<String> list = new ArrayList<>();
                    for (int i = 0; i < w.length(); i++) list.add(w.optString(i));
                    r.warn = list;
                }
            }
            return r;
        } catch (Exception e) {
            return null;
        }
    }

    @Nullable
    private static String str(JSONObject o, String k) {
        return o.isNull(k) ? null : o.optString(k, null);
    }

    @Nullable
    private static Float num(JSONObject o, String k) {
        if (o.isNull(k)) return null;
        double d = o.optDouble(k, Double.NaN);
        return Double.isNaN(d) ? null : (float) d;
    }

    private static String stripSlash(String s) {
        String t = s == null ? "" : s.trim();
        while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        return t;
    }
}
