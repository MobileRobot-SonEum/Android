package com.damum.daycaretemi.server;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.damum.daycaretemi.ai.TeacherStep;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * temi 화면 '선생님 AI'용 서버 API (temi_teacher 키, Server/docs/temi_api.md '선생님 AI' 절).
 * <ul>
 *   <li>POST /agent/teacher — 교사 지시 (needs_teacher면 session_id로 이어 감)</li>
 *   <li>POST /robot/stop — 정지 (LLM 미경유)</li>
 *   <li>GET /robot/jobs/{id} — 로봇 작업 상태</li>
 * </ul>
 * 결과 콜백은 메인 스레드. 지시·답변 원문은 로그에 남기지 않는다(글자 수·상태만).
 */
public final class TeacherApi {

    private static final String TAG = "TeacherApi";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final int MAX_INSTRUCTION = 2000;

    public static final class Reply {
        /** completed / needs_teacher / failed */
        public final String status;
        public final String answer;
        public final String question;
        public final boolean timedOut;
        public final boolean emergencyRedirect;
        /** 처리 중에 정지(/robot/stop)가 와서 멈춤 (status=failed). 정지 뒤 로봇 명령은 보내지 않았음 */
        public final boolean stopped;
        /** needs_teacher일 때만: 교사의 답과 함께 보내면 이어 감 (10분) */
        public final String sessionId;
        public final List<TeacherStep> steps;
        public final String model;

        Reply(JSONObject j) throws JSONException {
            status = j.getString("status");
            answer = j.optString("answer", "");
            question = AgentApi.optStringOrNull(j, "question");
            timedOut = j.optBoolean("timed_out", false);
            emergencyRedirect = j.optBoolean("emergency_redirect", false);
            stopped = j.optBoolean("stopped", false);
            sessionId = AgentApi.optStringOrNull(j, "session_id");
            model = j.optString("model", "");
            steps = Collections.unmodifiableList(parseSteps(j.optJSONArray("trace")));
        }

        public boolean needsTeacher() {
            return "needs_teacher".equals(status);
        }

        public boolean failed() {
            return "failed".equals(status);
        }
    }

    public static final class Job {
        public final String id;
        public final String action;
        public final String status;
        /** temi가 보낸 실패·취소 이유 (detail.message) */
        public final String message;
        /** 최신 중간 상태 (배식: waiting_confirm / serving). 없으면 null */
        public final String progressStatus;
        public final int progressIndex, progressTables, servedTotal, totalCount;
        /** 결과의 건너뛴 식탁 이름들 (", "로 이음), 없으면 null */
        public final String skippedTables;

        Job(JSONObject j) {
            id = j.optString("id");
            action = j.optString("action");
            status = j.optString("status");
            JSONObject d = j.optJSONObject("detail");
            message = d == null ? null : AgentApi.optStringOrNull(d, "message");
            JSONObject p = j.optJSONObject("progress");
            JSONObject pd = p == null ? null : p.optJSONObject("detail");
            progressStatus = p == null ? null : AgentApi.optStringOrNull(p, "status");
            progressIndex = pd == null ? -1 : pd.optInt("index", -1);
            progressTables = pd == null ? -1 : pd.optInt("tables", -1);
            // 결과가 있으면 결과 기준, 없으면 progress 기준
            JSONObject counts = d != null && d.has("served_total") ? d : pd;
            servedTotal = counts == null ? -1 : counts.optInt("served_total", -1);
            totalCount = counts == null ? -1 : counts.optInt("total", -1);
            String skipped = null;
            JSONArray tables = d == null ? null : d.optJSONArray("tables");
            if (tables != null) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < tables.length(); i++) {
                    JSONObject t = tables.optJSONObject(i);
                    if (t != null && t.optBoolean("skipped")) sb.append(sb.length() == 0 ? "" : ", ").append(t.optString("name"));
                }
                if (sb.length() > 0) skipped = sb.toString();
            }
            skippedTables = skipped;
        }
    }

    private final Context appContext;
    private final Handler main = new Handler(Looper.getMainLooper());

    public TeacherApi(Context context) {
        appContext = context.getApplicationContext();
    }

    /**
     * POST /agent/teacher. 서버는 지시 하나를 최대 60초 처리 → 읽기 75초.
     * @param sessionId 앞 응답이 needs_teacher였으면 그 session_id (instruction = 교사의 답), 아니면 null
     */
    public Call instruct(String instruction, String sessionId, AgentApi.ResultCallback<Reply> cb) {
        String problem = TeacherConfig.problem();
        if (problem != null) return fail(cb, AgentError.config(problem));
        String text = instruction == null ? "" : instruction.trim();
        if (text.isEmpty()) return fail(cb, new AgentError(AgentError.Kind.CLIENT, 0, "빈 지시는 보내지 않습니다."));
        if (text.length() > MAX_INSTRUCTION) text = text.substring(0, MAX_INSTRUCTION);
        String body;
        try {
            JSONObject j = new JSONObject().put("instruction", text);
            if (sessionId != null) j.put("session_id", sessionId);
            body = j.toString();
        } catch (JSONException e) {
            return fail(cb, AgentError.badResponse("요청 JSON 생성 실패"));
        }
        OkHttpClient client = client(75, cb);
        if (client == null) return null;
        Request req = authed("/agent/teacher").post(RequestBody.create(body, JSON)).build();
        Log.i(TAG, "instruct: 글자 수 " + text.length() + (sessionId != null ? " (이어 가기)" : ""));
        Call call = client.newCall(req);
        call.enqueue(new JsonCallback<>(cb, json -> {
            Reply r = new Reply(json);
            Log.i(TAG, "instruct 응답: status=" + r.status + " steps=" + r.steps.size() + " timed_out=" + r.timedOut
                    + " emergency=" + r.emergencyRedirect + " stopped=" + r.stopped + " model=" + r.model);
            return r;
        }));
        return call;
    }

    /** POST /robot/stop (이 temi만). 409 = 서버에 temi가 연결되어 있지 않음 */
    public Call stop(AgentApi.ResultCallback<Boolean> cb) {
        String problem = TeacherConfig.problem();
        if (problem != null) return fail(cb, AgentError.config(problem));
        String body;
        try {
            body = new JSONObject().put("device_id", ServerConfig.DEVICE_ID_VALUE).toString();
        } catch (JSONException e) {
            return fail(cb, AgentError.badResponse("요청 JSON 생성 실패"));
        }
        OkHttpClient client = client(10, cb);
        if (client == null) return null;
        Call call = client.newCall(authed("/robot/stop").post(RequestBody.create(body, JSON)).build());
        Log.i(TAG, "stop 요청");
        call.enqueue(new JsonCallback<>(cb, json -> {
            boolean acked = json.optBoolean("all_acked", false);
            Log.i(TAG, "stop 응답: all_acked=" + acked);
            return acked;
        }));
        return call;
    }

    /** GET /robot/jobs/{id} */
    public Call job(String jobId, AgentApi.ResultCallback<Job> cb) {
        String problem = TeacherConfig.problem();
        if (problem != null) return fail(cb, AgentError.config(problem));
        OkHttpClient client = client(5, cb);
        if (client == null) return null;
        Call call = client.newCall(authed("/robot/jobs/" + jobId).get().build());
        call.enqueue(new JsonCallback<>(cb, Job::new));
        return call;
    }

    /** 오류를 선생님 화면에 보일 문장으로 (temi_teacher 키 기준) */
    public static String message(AgentError e) {
        switch (e.kind) {
            case UNAUTHORIZED: return "401 — agent.teacherApiKey가 없거나 틀립니다. local.properties를 확인하세요.";
            case FORBIDDEN: return "403 — 이 키로는 쓸 수 없는 요청입니다. 서버에 temi_teacher 역할이 있는지 확인하세요.";
            case CLIENT:
                if (e.httpCode == 404) return "이어 갈 대화가 사라졌어요(10분 지남 또는 서버 재시작). 처음부터 다시 지시해 주세요.";
                if (e.httpCode == 409) return "서버에 이 temi가 연결되어 있지 않아요.";
                return e.userMessage();
            default: return e.userMessage();
        }
    }

    // ------------------------------------------------------------ 내부

    static List<TeacherStep> parseSteps(JSONArray trace) {
        List<TeacherStep> out = new ArrayList<>();
        if (trace == null) return out;
        for (int i = 0; i < trace.length(); i++) {
            JSONObject t = trace.optJSONObject(i);
            if (t == null || !"tool".equals(t.optString("type"))) continue;
            Map<String, String> args = new LinkedHashMap<>();
            JSONObject a = t.optJSONObject("arguments");
            if (a != null) {
                for (Iterator<String> it = a.keys(); it.hasNext(); ) {
                    String k = it.next();
                    Object v = a.opt(k);
                    args.put(k, v instanceof JSONArray ? join((JSONArray) v) : String.valueOf(v));
                }
            }
            boolean ok = t.optBoolean("ok", false);
            JSONObject result = t.optJSONObject("result");
            String jobId = result == null ? null : AgentApi.optStringOrNull(result, "job_id");
            out.add(new TeacherStep(t.optString("name"), args, ok, AgentApi.optStringOrNull(t, "error"), jobId));
        }
        return out;
    }

    private static String join(JSONArray arr) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            if (i > 0) sb.append(", ");
            Object o = arr.opt(i);
            if (o instanceof JSONObject && ((JSONObject) o).has("name") && ((JSONObject) o).has("count")) {
                sb.append(((JSONObject) o).optString("name")).append(' ').append(((JSONObject) o).optInt("count")).append("명");
            } else {
                sb.append(o);
            }
        }
        return sb.toString();
    }

    private Request.Builder authed(String path) {
        return new Request.Builder().url(ServerConfig.BASE_URL + path).header("X-API-Key", TeacherConfig.API_KEY);
    }

    private <T> OkHttpClient client(int readTimeoutS, AgentApi.ResultCallback<T> cb) {
        try {
            return TrustedHttp.get(appContext).newBuilder().readTimeout(readTimeoutS, TimeUnit.SECONDS).build();
        } catch (IllegalStateException e) {
            fail(cb, AgentError.fromThrowable(e));
            return null;
        }
    }

    private <T> Call fail(AgentApi.ResultCallback<T> cb, AgentError err) {
        main.post(() -> cb.onError(err));
        return null;
    }

    private interface Parser<T> {
        T parse(JSONObject json) throws JSONException;
    }

    private final class JsonCallback<T> implements Callback {
        private final AgentApi.ResultCallback<T> cb;
        private final Parser<T> parser;

        JsonCallback(AgentApi.ResultCallback<T> cb, Parser<T> parser) {
            this.cb = cb;
            this.parser = parser;
        }

        @Override
        public void onFailure(Call call, IOException e) {
            if (call.isCanceled()) return;
            AgentError err = AgentError.fromThrowable(e);
            Log.w(TAG, "요청 실패: " + err.kind);
            deliver(call, () -> cb.onError(err));
        }

        @Override
        public void onResponse(Call call, Response response) {
            try (ResponseBody rb = response.body()) {
                String text = rb == null ? "" : rb.string();
                if (!response.isSuccessful()) {
                    AgentError err = AgentError.fromHttp(response.code(), "");   // 본문(지시가 섞일 수 있음)은 남기지 않음
                    Log.w(TAG, "HTTP 오류: " + response.code());
                    deliver(call, () -> cb.onError(err));
                    return;
                }
                T result = parser.parse(new JSONObject(text));
                deliver(call, () -> cb.onSuccess(result));
            } catch (JSONException e) {
                Log.w(TAG, "응답 JSON 오류");
                deliver(call, () -> cb.onError(AgentError.badResponse("JSON")));
            } catch (IOException e) {
                if (call.isCanceled()) return;
                AgentError err = AgentError.fromThrowable(e);
                deliver(call, () -> cb.onError(err));
            }
        }

        private void deliver(Call call, Runnable r) {
            main.post(() -> {
                if (!call.isCanceled()) r.run();
            });
        }
    }
}
