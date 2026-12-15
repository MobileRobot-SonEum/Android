import android.os.Handler;
import com.damum.daycaretemi.robot.RobotController;
import com.damum.daycaretemi.safety.CryResponseSession;
import com.damum.daycaretemi.safety.CryResponseSession.Phase;
import com.damum.daycaretemi.safety.CrySignal;
import com.damum.daycaretemi.safety.SafetyEvent;
import com.damum.daycaretemi.vision.CryingCues;
import java.util.*;

/** 울음 대응: 방향 회전 → 카메라 확인 → 다가가기 → 안부 → 알람 → 선생님 확인. 그리고 표정·자세 규칙. */
public final class CryResponseScenarios {

    static class Bot implements RobotController {
        final List<Listener> ls = new ArrayList<>();
        final List<String> calls = new ArrayList<>();
        boolean ready = true;
        public void start() {}
        public boolean isReady() { return ready; }
        public void speak(String t) { calls.add("speak:" + t); }
        public void cancelSpeech() { calls.add("cancelSpeech"); }
        public void goTo(String l) {}
        public void setCautiousNavigation(boolean on) {}
        public void turnBy(int d) { calls.add("turn:" + d); }
        public void tiltHead(int d) { calls.add("tilt:" + d); }
        public void stopMovement() { calls.add("stop"); }
        public void approachPerson() { calls.add("approach"); }
        public void stopApproach() { calls.add("stopApproach"); }
        public void askQuestion(String prompt) { calls.add("ask"); }
        public void finishConversation() {}
        public List<String> getLocations() { return Collections.emptyList(); }
        public void requestDetectionPermission() {}
        public boolean isDetectionConfigured() { return true; }
        public String detectionStatus() { return ""; }
        public void addListener(Listener l) { ls.add(l); }
        public void removeListener(Listener l) { ls.remove(l); }
        List<Listener> each() { return new ArrayList<>(ls); }
        void turned() { for (Listener l : each()) l.onTurnStatus(MoveStatus.COMPLETE); }
        void approach(ApproachStatus s) { for (Listener l : each()) l.onApproachStatus(s); }
        void spoke(String t) { for (Listener l : each()) l.onSpeechStatus(t, SpeechStatus.COMPLETED); }
        void disconnect() { ready = false; for (Listener l : each()) l.onReadyChanged(false); }
        boolean did(String c) { return calls.contains(c); }
        String lastTurn() {
            for (int i = calls.size() - 1; i >= 0; i--) if (calls.get(i).startsWith("turn:")) return calls.get(i);
            return null;
        }
    }

    static class Cam implements CryResponseSession.Vision {
        boolean available = true;
        boolean on;
        int starts;
        CryResponseSession.FrameSink sink;
        public boolean available() { return available; }
        public void start(CryResponseSession.FrameSink s) { sink = s; on = true; starts++; }
        public void stop() { on = false; }
        void frame(CryingCues.Result r) { sink.onFrame(r); }
        void error() { sink.onVisionError("test"); }
    }

    static class Siren implements CryResponseSession.Alarm {
        boolean on;
        int starts;
        public void start() { on = true; starts++; }
        public void stop() { on = false; }
    }

    static class Log implements CryResponseSession.Reporter {
        final List<String> phases = new ArrayList<>();
        Boolean confirmed;
        public void detected(String id, SafetyEvent e) { phases.add("detected"); ok(id.startsWith("cry-"), "incident id"); }
        public void alerted(String id, long t, boolean c) { phases.add("alerted"); confirmed = c; }
        public void resolved(String id, long t) { phases.add("resolved"); }
    }

    static Bot bot; static Cam cam; static Siren siren; static Log log; static CryResponseSession s;
    static List<CryResponseSession.Snapshot> snaps;

    static void setup() {
        Handler.reset();
        bot = new Bot(); cam = new Cam(); siren = new Siren(); log = new Log();
        s = new CryResponseSession(bot, cam, siren, log);
        s.attach();
        snaps = new ArrayList<>();
        s.addListener(snaps::add);
    }

    static boolean cry(Float dir) {
        return s.onCry(SafetyEvent.cry(SafetyEvent.Source.SOUND, dir, 0.9f), android.os.SystemClock.now);
    }

    static CryingCues.Result crying(float x) {
        // 두 손이 얼굴에 + 고개 숙임 → 점수 높음
        return CryingCues.evaluate(pose(x, true, true), null);
    }

    static CryingCues.Result calm(float x) {
        return CryingCues.evaluate(pose(x, false, false), null);
    }

    /** 사람 한 명 자세 (x = 코 가로 위치) */
    static float[] pose(float x, boolean handsOnFace, boolean headDown) {
        float[] p = new float[66];
        Arrays.fill(p, -1f);
        float noseY = headDown ? 0.48f : 0.30f;
        set(p, 0, x, noseY);
        set(p, 2, x - 0.02f, noseY - 0.02f);
        set(p, 5, x + 0.02f, noseY - 0.02f);
        set(p, 11, x - 0.1f, 0.5f);
        set(p, 12, x + 0.1f, 0.5f);
        if (handsOnFace) {
            set(p, 15, x - 0.03f, noseY + 0.02f);
            set(p, 16, x + 0.03f, noseY + 0.02f);
        } else {
            set(p, 15, x - 0.12f, 0.75f);
            set(p, 16, x + 0.12f, 0.75f);
        }
        return p;
    }

    static void set(float[] p, int i, float x, float y) { p[i * 2] = x; p[i * 2 + 1] = y; }

    static void ok(boolean b, String why) { if (!b) throw new AssertionError(why); }
    static void eq(Object a, Object e, String why) { if (!Objects.equals(a, e)) throw new AssertionError(why + ": " + a + " != " + e); }
    static void after(long ms) { Handler.advance(ms); }

    public static void main(String[] args) {
        cues();
        signal();
        happyPath();
        centering();
        noTurnWhenAhead();
        noCamera();
        cameraError();
        notFound();
        personButNotCrying();
        deadline();
        robotNotReady();
        disconnectWhileApproaching();
        busyAndCooldown();
        System.out.println("CryResponseScenarios OK");
    }

    static void cues() {
        eq(SafetyEvent.normalizeDegrees(270f), -90f, "270 → -90");
        eq(SafetyEvent.normalizeDegrees(-200f), 160f, "-200 → 160");
        eq(SafetyEvent.normalizeDegrees(-180f), 180f, "-180 → 180");
        eq(SafetyEvent.cry(SafetyEvent.Source.SOUND, 350f, null).directionDeg, -10f, "event normalizes");

        ok(!CryingCues.evaluate(null, null).personVisible, "nobody");
        CryingCues.Result c = crying(0.5f);
        ok(c.crying() && c.cues.contains("손") && c.cues.contains("고개"), "hands + head down = crying: " + c);
        ok(!calm(0.5f).crying() && calm(0.5f).personVisible, "calm person is not crying: " + calm(0.5f));
        ok(!CryingCues.evaluate(pose(0.5f, false, true), null).crying(), "head down alone is not enough");

        // 얼굴: 입 크게 + 눈 감음 → 우는 얼굴 (+ 손 하나)
        float[] face = new float[184];
        Arrays.fill(face, 0.5f);
        setF(face, 13, 0.46f, 0.60f); setF(face, 57, 0.54f, 0.60f);      // 입 너비 0.08
        setF(face, 2, 0.50f, 0.58f); setF(face, 3, 0.50f, 0.62f);        // 입 벌림 0.04 → 0.5
        setF(face, 5, 0.44f, 0.45f); setF(face, 29, 0.48f, 0.45f);       // 눈 너비 0.04
        setF(face, 38, 0.46f, 0.449f); setF(face, 31, 0.46f, 0.451f);    // 눈 거의 감음
        setF(face, 73, 0.52f, 0.45f); setF(face, 49, 0.56f, 0.45f);
        setF(face, 82, 0.54f, 0.449f); setF(face, 75, 0.54f, 0.451f);
        CryingCues.Result f = CryingCues.evaluate(pose(0.5f, false, false), face);
        ok(f.crying() && f.cues.contains("우는 얼굴"), "crying face: " + f);

        CryingCues.Tracker t = new CryingCues.Tracker();
        t.add(crying(0.5f)); t.add(calm(0.5f)); t.add(crying(0.5f));
        ok(!t.confirmed(), "2 of 5 not enough");
        t.add(crying(0.5f));
        ok(t.confirmed(), "3 of 5 confirms");
        System.out.println("PASS: crying cues / tracker / direction normalize");
    }

    static void setF(float[] f, int i, float x, float y) { f[i * 2] = x; f[i * 2 + 1] = y; }

    static CrySignal.Reading reading(String id, String phase, Float theta, Float turnBy, Float conf, String... warn) {
        CrySignal.Reading r = new CrySignal.Reading();
        r.crying = true; r.cry = true; r.eventId = id; r.phase = phase;
        r.theta = theta; r.turnBy = turnBy; r.conf = conf; r.cryScore = 0.86f;
        r.warn = Arrays.asList(warn);
        return r;
    }

    /** 팀원 명세 kinder.cry.v2: theta 오른쪽+, turn_by = -theta (temi turnBy, 왼쪽+) */
    static void signal() {
        CrySignal sig = new CrySignal();
        CrySignal.Decision d = sig.accept(reading("cry_1", "final", 39.8f, -39.8f, 0.72f));
        ok(d != null && d.directionDeg == -39.8f && d.noTurnReason == null, "turn_by used as-is (sound on the right → turn right)");
        eq(d.confidence, 0.86f, "cry_score as confidence");
        ok(sig.accept(reading("cry_1", "track", 10f, -10f, 0.9f)) == null, "same event_id once");
        d = sig.accept(reading("cry_2", "track", -90f, null, 0.8f));
        ok(d != null && d.directionDeg == 90f, "first seen as track (missed final), no turn_by → -theta");
        ok(sig.accept(reading("cry_3", "end", 0f, 0f, 0.9f)) == null, "end is not a new cry");
        CrySignal.Reading notCrying = reading("cry_4", "final", 0f, 0f, 0.9f);
        notCrying.crying = false;
        ok(sig.accept(notCrying) == null, "already ended (crying=false) → ignore");
        CrySignal.Reading noCry = reading("cry_5", "final", 0f, 0f, 0.9f);
        noCry.cry = false;
        ok(sig.accept(noCry) == null, "cry=false → ignore");
        d = sig.accept(reading("cry_6", "final", 30f, -30f, 0.2f));
        ok(d != null && d.directionDeg == null && d.noTurnReason.contains("신뢰도"), "low conf → cry accepted, no turn");
        d = sig.accept(reading("cry_7", "final", 170f, -170f, 0.9f, "no_calib"));
        ok(d != null && d.directionDeg == null, "no_calib → do not trust direction");
        d = sig.accept(reading("cry_8", "final", 30f, -30f, 0.9f, "wide_peak"));
        ok(d != null && d.directionDeg == null, "wide_peak → no turn");
        d = sig.accept(reading("cry_9", "final", null, null, null));
        ok(d != null && d.directionDeg == null, "nulls → no turn");
        System.out.println("PASS: kinder.cry.v2 signal (turn_by sign, dedupe, phase, conf/warn gating)");
    }

    static void happyPath() {
        setup();
        ok(cry(90f), "accepted");
        eq(s.phase(), Phase.TURNING, "turn first");
        ok(bot.did("turn:90") && bot.did("tilt:" + CryResponseSession.LOOK_TILT_DEG), "turn toward sound + tilt");
        eq(log.phases, List.of("detected"), "detected reported");
        bot.turned();
        eq(s.phase(), Phase.LOOKING, "looking");
        ok(cam.on, "camera on");
        cam.frame(crying(0.5f));   // 회전 직후 흔들린 프레임 → 무시
        after(900);
        cam.frame(crying(0.5f)); cam.frame(crying(0.5f));
        eq(s.phase(), Phase.LOOKING, "need 3 frames");
        cam.frame(crying(0.52f));
        eq(s.phase(), Phase.APPROACHING, "confirmed + centered → approach");
        ok(!cam.on, "camera released before temi detection");
        ok(bot.did("approach"), "approachPerson");
        bot.approach(RobotController.ApproachStatus.ARRIVED);
        eq(s.phase(), Phase.COMFORTING, "comfort");
        ok(bot.did("speak:" + CryResponseSession.COMFORT_TEXT), "asks if okay");
        ok(!bot.did("ask"), "does not listen to child (cloud ASR)");
        bot.spoke(CryResponseSession.COMFORT_TEXT);
        eq(s.phase(), Phase.ALARM, "alarm");
        ok(siren.on, "siren");
        after(1);
        ok(bot.did("speak:" + CryResponseSession.CALL_TEXT), "calls teacher");
        eq(log.confirmed, true, "alerted with camera confirmation");
        ok(snaps.get(snaps.size() - 1).childConfirmed, "snapshot confirmed");
        int calls = Collections.frequency(bot.calls, "speak:" + CryResponseSession.CALL_TEXT);
        after(20_000);
        eq(Collections.frequency(bot.calls, "speak:" + CryResponseSession.CALL_TEXT), calls + 1, "repeat call every 20s");
        s.resolve(android.os.SystemClock.now);
        eq(s.phase(), Phase.IDLE, "resolved");
        ok(!siren.on && bot.did("tilt:0"), "siren off, head back");
        eq(log.phases, List.of("detected", "alerted", "resolved"), "event phases");
        System.out.println("PASS: cry → turn → camera confirm → approach → comfort → alarm → teacher resolve");
    }

    static void centering() {
        setup();
        cry(-90f);
        ok(bot.did("turn:-90"), "turn right");
        bot.turned();
        after(900);
        for (int i = 0; i < 3; i++) cam.frame(crying(0.2f));
        eq(s.phase(), Phase.CENTERING, "child on the left of the image");
        eq(bot.lastTurn(), "turn:18", "(0.5-0.2)*60 = 18° left");
        bot.turned();
        eq(s.phase(), Phase.LOOKING, "look again");
        after(900);
        cam.frame(crying(0.48f));
        eq(s.phase(), Phase.APPROACHING, "centered → approach (already confirmed)");
        System.out.println("PASS: centering turn toward the crying child");
    }

    static void noTurnWhenAhead() {
        setup();
        cry(10f);
        eq(s.phase(), Phase.LOOKING, "small angle → look directly");
        ok(bot.lastTurn() == null, "no turn");
        setup();
        cry(null);
        eq(s.phase(), Phase.LOOKING, "unknown direction → look ahead");
        System.out.println("PASS: no turn when sound is ahead / unknown");
    }

    static void noCamera() {
        setup();
        cam.available = false;
        cry(90f);
        bot.turned();
        eq(s.phase(), Phase.APPROACHING, "no camera → approach nearest person");
        ok(cam.starts == 0, "camera never started");
        System.out.println("PASS: without camera → approach directly");
    }

    static void cameraError() {
        setup();
        cry(90f);
        bot.turned();
        cam.error();
        eq(s.phase(), Phase.APPROACHING, "camera error → approach");
        bot.approach(RobotController.ApproachStatus.LOST);
        eq(s.phase(), Phase.COMFORTING, "lost → still comfort");
        after(10_001);   // SPEECH_TIMEOUT_MS
        eq(s.phase(), Phase.ALARM, "speech timeout → alarm");
        System.out.println("PASS: camera error → approach, lost → comfort, speech timeout → alarm");
    }

    static void notFound() {
        setup();
        cry(90f);
        bot.turned();
        after(9_000);
        eq(s.phase(), Phase.TURNING, "nobody → scan");
        eq(bot.lastTurn(), "turn:45", "scan +45");
        bot.turned();
        after(9_000);
        eq(bot.lastTurn(), "turn:-90", "scan other side");
        bot.turned();
        after(9_000);
        eq(s.phase(), Phase.ALARM, "not found → alarm here");
        after(1);
        ok(bot.did("speak:" + CryResponseSession.CALL_TEXT_NOT_FOUND), "not-found call");
        eq(log.confirmed, false, "alerted without confirmation");
        ok(!bot.did("approach"), "did not approach");
        System.out.println("PASS: not found after scanning → alarm");
    }

    static void personButNotCrying() {
        setup();
        cry(90f);
        bot.turned();
        after(900);
        for (int i = 0; i < 10; i++) cam.frame(calm(0.5f));
        after(8_000);
        eq(s.phase(), Phase.APPROACHING, "a person kept in view → go check");
        ok(snaps.get(snaps.size() - 1).detail.contains("확인 못"), "says not confirmed");
        System.out.println("PASS: person in view but no crying cues → still approach to check");
    }

    static void deadline() {
        setup();
        cry(90f);   // 로봇이 아무 응답도 안 함
        after(44_000);
        ok(s.phase() != Phase.ALARM, "not yet");
        after(1_100);
        eq(s.phase(), Phase.ALARM, "45s deadline → alarm");
        System.out.println("PASS: 45s deadline forces alarm");
    }

    static void robotNotReady() {
        setup();
        bot.ready = false;
        cry(90f);
        eq(s.phase(), Phase.ALARM, "no temi → alarm on tablet");
        ok(siren.on, "siren");
        System.out.println("PASS: temi not connected → alarm immediately");
    }

    static void disconnectWhileApproaching() {
        setup();
        cam.available = false;
        cry(90f);
        bot.turned();
        eq(s.phase(), Phase.APPROACHING, "approaching");
        bot.disconnect();
        eq(s.phase(), Phase.ALARM, "disconnect → alarm");
        ok(bot.did("stopApproach"), "approach stopped");
        System.out.println("PASS: disconnect during approach → alarm");
    }

    static void busyAndCooldown() {
        setup();
        cry(90f);
        ok(!cry(-90f), "busy → ignore");
        s.resolve(android.os.SystemClock.now);   // 선생님이 일찍 와서 확인
        eq(log.phases, List.of("detected", "resolved"), "resolved without alert");
        after(10_000);
        ok(!cry(90f), "cooldown → ignore");
        after(21_000);
        ok(cry(90f), "after cooldown → accept");
        System.out.println("PASS: busy / early resolve / cooldown");
    }
}
