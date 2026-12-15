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
import java.util.Iterator;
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
 * 팀원 울음 분석기·서버({@code kinder.cry.v2}, '소리_API_명세.md') → temi. 새 울음이면 {@link SafetyEventBus}에 올린다.
 * 회전부터 알람까지는 temi 앱({@link CryResponseSession})이 한다 — 서버 쪽 자동 회전(doa_auto_turn)은 꺼야 한다.
 *
 * <p>{@code cry.serverUrl}의 앞부분으로 방식이 정해진다.
 * <ul>
 *   <li>{@code ws://…} — <b>서버 WebSocket</b>(명세 1장 "서버 → temi 앱"). 서버가 밀어 주는 울음 메시지를 받는다.
 *       끊기면 3초부터 2배씩 최대 30초 간격으로 다시 연결. 메시지는 POST /api/doa 본문과 같은 v2 객체로 가정하고,
 *       {"data": {…}}처럼 한 번 감싸 와도 v2 객체를 찾아 읽는다.</li>
 *   <li>{@code http://…} — 분석기 {@code GET /api/cry} 1초 폴링(명세 6장, 같은 랜).</li>
 *   <li>ws:// 주소가 WebSocket을 지원하지 않으면(서버가 일반 HTTP로 응답) 자동으로 같은 주소의 GET 폴링으로 바뀐다.
 *       예: {@code ws://172.20.10.2:8080/api/cry} → {@code GET http://172.20.10.2:8080/api/cry}.</li>
 * </ul>
 * 판단 규칙(중복·phase·conf·warn)은 {@link CrySignal}.
 */
public final class CryAudioLink {

    private static final String TAG = "CryAudioLink";
    private static final long POLL_MS = 1_000;
    private static final long MAX_POLL_MS = 10_000;
    private static final long FIRST_RECONNECT_MS = 3_000;
    private static final long MAX_RECONNECT_MS = 30_000;

    private final String url = BuildConfig.CRY_SERVER_URL.trim();
    /** WebSocket으로 받는 중이면 true. 서버가 WebSocket을 지원하지 않으면(일반 HTTP 응답) 폴링으로 바뀐다 */
    private boolean push = url.startsWith("ws://") || url.startsWith("wss://");
    /** 폴링 주소: http(s)://호스트:포트/api/cry (설정이 ws://…/api/cry여도 같은 주소를 GET) */
    private final String pollUrl = pollUrlFor(url);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final OkHttpClient wsClient = new OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .pingInterval(10, TimeUnit.SECONDS)
            .build();
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build();
    private final CrySignal signal = new CrySignal();

    private boolean started;
    private volatile String state = "시작 전";

    // 폴링
    private boolean inFlight;
    private int failures;
    private final Runnable poll = this::poll;

    // WebSocket
    private WebSocket socket;
    private long reconnectMs = FIRST_RECONNECT_MS;
    private final Runnable connect = this::connect;

    /** 설정 문제 설명, 없으면 null */
    public String problem() {
        if (url.isEmpty()) return "cry.serverUrl 없음";
        if (!push && !url.startsWith("http://") && !url.startsWith("https://"))
            return "cry.serverUrl은 ws://서버:포트/경로 또는 http://노트북:8080";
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

    // ------------------------------------------------------------------ WebSocket (서버가 밀어 줌)

    private void connect() {
        state = "연결 중";
        socket = wsClient.newWebSocket(new Request.Builder().url(url).build(), new WebSocketListener() {
            private boolean opened;

            @Override public void onOpen(@NonNull WebSocket ws, @NonNull Response response) {
                opened = true;
                main.post(() -> {
                    reconnectMs = FIRST_RECONNECT_MS;
                    state = "연결됨";
                    Log.i(TAG, "울음 서버 WebSocket 연결됨");
                });
            }

            @Override public void onMessage(@NonNull WebSocket ws, @NonNull String text) {
                main.post(() -> onPushed(text));
            }

            @Override public void onClosing(@NonNull WebSocket ws, int code, @NonNull String reason) {
                ws.close(1000, null);
            }

            @Override public void onFailure(@NonNull WebSocket ws, @NonNull Throwable t, @Nullable Response r) {
                if (r != null && !opened) {
                    // 서버가 HTTP로 답함 = 이 주소는 WebSocket이 아님 (명세 6장 GET /api/cry) → 같은 주소를 1초 폴링
                    int code = r.code();
                    main.post(() -> switchToPolling("WebSocket 미지원(HTTP " + code + ")"));
                    return;
                }
                String why = r != null ? "HTTP " + r.code() : t.getClass().getSimpleName();
                main.post(() -> reconnectLater("연결 실패 " + why));
            }

            @Override public void onClosed(@NonNull WebSocket ws, int code, @NonNull String reason) {
                main.post(() -> reconnectLater("끊김 " + code));
            }
        });
    }

    private void reconnectLater(String why) {
        socket = null;
        state = why + " — " + (reconnectMs / 1000) + "초 뒤 다시 연결";
        Log.w(TAG, state);
        main.removeCallbacks(connect);
        main.postDelayed(connect, reconnectMs);
        reconnectMs = Math.min(MAX_RECONNECT_MS, reconnectMs * 2);
    }

    private void switchToPolling(String why) {
        socket = null;
        push = false;
        main.removeCallbacks(connect);
        Log.i(TAG, why + " → " + pollUrl + " 1초 폴링으로 전환");
        state = "연결 중";
        main.post(poll);
    }

    private void onPushed(String text) {
        CrySignal.Reading r = parsePushed(text);
        if (r == null) {
            Log.i(TAG, "울음 메시지가 아님 (" + text.length() + "자) — 무시");
            return;
        }
        state = "연결됨" + (r.crying ? " · 최근 울음 " + r.phase : "");
        deliver(r);
    }

    /**
     * 서버가 밀어 준 메시지 → Reading. v2 객체가 맨 위에 있거나 한 단계 안({"data": {…}} 등)에 있으면 읽는다.
     * 밀어 준 메시지에는 crying 필드가 없으므로 phase가 final·track이면 울음 중으로 본다(감싼 쪽에 crying이 있으면 그 값).
     */
    @Nullable
    static CrySignal.Reading parsePushed(String text) {
        try {
            JSONObject o = new JSONObject(text);
            if (o.optJSONObject("last") != null) return parsePolled(text);   // /api/cry 상태 형식을 그대로 밀어 준 경우
            JSONObject v2 = CrySignal.SCHEMA.equals(o.optString("schema")) ? o : null;
            if (v2 == null) {
                for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                    JSONObject inner = o.optJSONObject(it.next());
                    if (inner != null && CrySignal.SCHEMA.equals(inner.optString("schema"))) { v2 = inner; break; }
                }
            }
            if (v2 == null) return null;
            CrySignal.Reading r = reading(v2);
            r.crying = o.has("crying") && v2 != o ? o.optBoolean("crying")
                    : "final".equals(r.phase) || "track".equals(r.phase);
            return r;
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 폴링 (같은 랜, GET /api/cry)

    private void poll() {
        if (inFlight) return;
        inFlight = true;
        client.newCall(new Request.Builder().url(pollUrl).get().build()).enqueue(new Callback() {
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
            CrySignal.Reading r = parsePolled(body);
            if (r == null) {
                state = "응답 형식이 다름 (" + CrySignal.SCHEMA + " 아님)";
            } else {
                state = r.crying ? "연결됨 · 울음 감지 중" : "연결됨";
                deliver(r);
            }
        } else {
            failures++;
            delay = Math.min(MAX_POLL_MS, POLL_MS * (1L << Math.min(failures, 4)));
            state = error + " — " + (delay / 1000) + "초 뒤 다시";
            if (failures == 1 || failures % 10 == 0) Log.w(TAG, state);
        }
        main.postDelayed(poll, delay);
    }

    /** GET /api/cry 응답 → Reading. 형식이 다르면 null */
    @Nullable
    static CrySignal.Reading parsePolled(String text) {
        try {
            JSONObject o = new JSONObject(text);
            if (!CrySignal.SCHEMA.equals(o.optString("schema"))) return null;
            JSONObject last = o.optJSONObject("last");
            CrySignal.Reading r = last == null ? new CrySignal.Reading() : reading(last);
            r.crying = o.optBoolean("crying", false);
            return r;
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------ 공통

    private void deliver(CrySignal.Reading r) {
        CrySignal.Decision d = signal.accept(r);
        if (d == null) return;
        Log.i(TAG, "새 울음 " + d.eventId + (d.directionDeg != null
                ? String.format(Locale.ROOT, " 방향 %+.0f°", d.directionDeg)
                : " (방향 안 씀: " + d.noTurnReason + ")"));
        SafetyEventBus.get().post(SafetyEvent.cry(SafetyEvent.Source.SOUND, d.directionDeg, d.confidence));
    }

    /** v2 울음 객체(POST /api/doa 본문 = /api/cry의 last) → Reading (crying은 호출한 쪽이 채움) */
    private static CrySignal.Reading reading(JSONObject v) {
        CrySignal.Reading r = new CrySignal.Reading();
        r.eventId = str(v, "event_id");
        r.phase = str(v, "phase");
        r.cry = v.optBoolean("cry", false);
        r.cryScore = num(v, "cry_score");
        r.theta = num(v, "theta");
        r.turnBy = num(v, "turn_by");
        r.conf = num(v, "conf");
        JSONArray w = v.optJSONArray("warn");
        if (w != null) {
            List<String> list = new ArrayList<>();
            for (int i = 0; i < w.length(); i++) list.add(w.optString(i));
            r.warn = list;
        }
        return r;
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

    /** ws://h:8080/api/cry → http://h:8080/api/cry, http://h:8080 → http://h:8080/api/cry */
    static String pollUrlFor(String configured) {
        String u = stripSlash(configured);
        if (u.startsWith("ws://")) u = "http://" + u.substring(5);
        else if (u.startsWith("wss://")) u = "https://" + u.substring(6);
        return u.endsWith("/api/cry") ? u : u + "/api/cry";
    }

    private static String stripSlash(String s) {
        String t = s == null ? "" : s.trim();
        while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        return t;
    }
}
