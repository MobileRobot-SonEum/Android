import android.os.Handler;
import com.damum.daycaretemi.meal.TableServingSession;
import com.damum.daycaretemi.meal.TableServingSession.Phase;
import com.damum.daycaretemi.meal.TableServingSession.Table;
import com.damum.daycaretemi.robot.RobotController;
import com.damum.daycaretemi.safety.SafetyEvent;
import com.damum.daycaretemi.safety.SafetyEventBus;
import java.util.*;

/** 식탁 순회 배식: 식탁마다 한 번씩만 가고, 식탁 인원만큼 고마워 → 다음 식탁 → 돌아가기. */
public final class TableServingScenarios {
    static class Bot implements RobotController {
        final List<Listener> ls = new ArrayList<>();
        final List<String> calls = new ArrayList<>();
        final List<String> gotos = new ArrayList<>();
        List<String> locations = Arrays.asList("home base", "식탁1", "식탁2", "식탁3");
        boolean ready = true;
        boolean cautiousThrows;
        public void start() {}
        public boolean isReady() { return ready; }
        public void speak(String t) { calls.add("speak"); }
        public void cancelSpeech() { calls.add("cancelSpeech"); }
        public void goTo(String l) { gotos.add(l); }
        public void setCautiousNavigation(boolean on) {
            if (on && cautiousThrows) throw new IllegalStateException("no permission");
            calls.add("cautious:" + on);
        }
        public void turnBy(int d) {}
        public void tiltHead(int d) {}
        public void stopMovement() { calls.add("stop"); }
        public void approachPerson() {}
        public void stopApproach() {}
        public void askQuestion(String prompt) {}
        public void finishConversation() {}
        public List<String> getLocations() { return locations; }
        public void requestDetectionPermission() {}
        public boolean isDetectionConfigured() { return true; }
        public String detectionStatus() { return ""; }
        public void addListener(Listener l) { ls.add(l); }
        public void removeListener(Listener l) { ls.remove(l); }
        void move(String loc, MoveStatus s) { for (Listener l : new ArrayList<>(ls)) l.onGoToStatus(loc, s, ""); }
        void arrive() { move(gotos.get(gotos.size() - 1), MoveStatus.COMPLETE); }
    }

    static TableServingSession.Snapshot last;
    static long t = 10_000;
    static TableServingSession session(Bot bot) {
        Handler.reset();
        last = null;
        TableServingSession s = new TableServingSession(bot, st -> last = st);
        s.attach();
        return s;
    }
    static void thank(TableServingSession s) { t += 5_000; s.thankYou(t); }
    static void eq(Object a, Object e, String why) { if (!Objects.equals(a, e)) throw new AssertionError(why + ": " + a + " != " + e); }
    static List<Table> plan(Object... kv) {
        List<Table> p = new ArrayList<>();
        for (int i = 0; i < kv.length; i += 2) p.add(new Table((String) kv[i], (Integer) kv[i + 1]));
        return p;
    }

    static void fullRoute() {
        Bot bot = new Bot(); TableServingSession s = session(bot);
        eq(last.phase, Phase.SETUP, "setup");
        s.start(plan("식탁1", 2, "식탁2", 1), "home base");
        eq(last.phase, Phase.MOVING, "moving");
        eq(bot.gotos, Arrays.asList("식탁1"), "go to table 1");
        eq(bot.calls.contains("cautious:true"), true, "cautious on");
        eq(last.canThank(), false, "no thank while moving");
        thank(s);
        eq(last.servedTotal, 0, "thank ignored while moving");
        bot.move("다른 곳", RobotController.MoveStatus.COMPLETE);
        eq(last.phase, Phase.MOVING, "other location's event ignored");
        bot.move("식탁1", RobotController.MoveStatus.COMPLETE);
        eq(last.phase, Phase.AT_TABLE, "at table 1");
        thank(s);
        eq(last.servedAtTable, 1, "1 at table");
        s.thankYou(t + 100);   // 두 번 눌림 방지
        eq(last.servedAtTable, 1, "double tap ignored");
        thank(s);
        eq(last.phase, Phase.MOVING, "table 1 done → next");
        eq(bot.gotos, Arrays.asList("식탁1", "식탁2"), "go to table 2");
        bot.arrive();
        thank(s);
        eq(last.phase, Phase.RETURNING, "last table done → return");
        eq(bot.gotos.get(2), "home base", "return home");
        bot.arrive();
        eq(last.phase, Phase.FINISHED, "finished");
        eq(last.servedTotal, 3, "3 served");
        eq(bot.calls.contains("cautious:false"), true, "cautious restored");
        // 같은 식탁에 다시 가지 않음
        eq(new HashSet<>(bot.gotos.subList(0, 2)).size(), 2, "each table once");
        System.out.println("PASS: route 식탁1(2) → 식탁2(1) → home / no revisit / double tap");
    }

    static void noHomeAndSkip() {
        Bot bot = new Bot(); TableServingSession s = session(bot);
        s.start(plan("식탁1", 3, "식탁2", 2), null);
        bot.arrive();
        thank(s);
        s.skipTable();   // 덜 받았어도 선생님이 다음 식탁
        eq(last.phase, Phase.MOVING, "skip → next table");
        eq(last.servedTotal, 1, "served kept");
        bot.arrive();
        thank(s); thank(s);
        eq(last.phase, Phase.FINISHED, "no home → finish at last table");
        eq(last.servedPerTable, Arrays.asList(1, 2), "per-table served");
        eq(last.skipped, Arrays.asList(true, false), "table 1 skipped (1/3)");
        System.out.println("PASS: skip table / finish without return");
    }

    static void idleHint() {
        Bot bot = new Bot(); TableServingSession s = session(bot);
        s.start(plan("식탁1", 2), null);
        bot.arrive();
        Handler.advance(31_000);
        eq(last.phase, Phase.AT_TABLE, "still waiting");
        eq(last.message.contains("다음 식탁"), true, "teacher hint after 30s");
        System.out.println("PASS: idle hint");
    }

    static void moveFailRetryPauseResume() {
        Bot bot = new Bot(); TableServingSession s = session(bot);
        s.start(plan("식탁1", 1, "식탁2", 1), null);
        bot.move("식탁1", RobotController.MoveStatus.ABORT);
        eq(last.phase, Phase.MOVING, "retry once");
        Handler.advance(2_000);
        eq(bot.gotos, Arrays.asList("식탁1", "식탁1"), "goTo again");
        bot.move("식탁1", RobotController.MoveStatus.ABORT);
        eq(last.phase, Phase.PAUSED, "paused after retry");
        eq(last.canSkip(), true, "can skip paused table");
        s.resume();
        eq(last.phase, Phase.MOVING, "resume");
        Handler.advance(120_001);
        eq(last.phase, Phase.PAUSED, "move timeout → paused");
        s.skipTable();
        eq(bot.gotos.get(bot.gotos.size() - 1), "식탁2", "skip unreachable table");
        eq(last.skipped.get(0), true, "unreachable table marked skipped");
        System.out.println("PASS: abort → retry → pause → resume / timeout → skip");
    }

    static void validation() {
        Bot bot = new Bot(); TableServingSession s = session(bot);
        s.start(plan(), null);
        eq(last.phase, Phase.SETUP, "empty plan");
        s.start(plan("식탁9", 2), null);
        eq(last.message.contains("저장돼 있지 않아요"), true, "unknown location");
        s.start(plan("식탁1", 2, "식탁1", 1), null);
        eq(last.message.contains("두 번"), true, "duplicate table");
        s.start(plan("식탁1", 0), null);
        eq(last.message.contains("친구 수"), true, "count range");
        s.start(plan("식탁1", 1), "없는 곳");
        eq(last.message.contains("돌아갈 위치"), true, "unknown home");
        s.start(plan("식탁1", 1), " Home Base ");
        eq(last.phase, Phase.MOVING, "case-insensitive locations");
        Bot b2 = new Bot(); b2.cautiousThrows = true; TableServingSession s2 = session(b2);
        s2.start(plan("식탁1", 1), null);
        eq(last.phase, Phase.SETUP, "no cautious → do not move");
        eq(b2.gotos.isEmpty(), true, "no goTo");
        Bot b3 = new Bot(); b3.ready = false; TableServingSession s3 = session(b3);
        s3.start(plan("식탁1", 1), null);
        eq(last.message.contains("연결"), true, "robot not ready");
        System.out.println("PASS: validation (empty/unknown/duplicate/count/home/permission/ready)");
    }

    static void stops() {
        Bot bot = new Bot(); TableServingSession s = session(bot);
        s.start(plan("식탁1", 2), null);
        bot.arrive();
        SafetyEventBus.get().post(SafetyEvent.now(SafetyEvent.Type.FALL_DETECTED, SafetyEvent.Source.DEV_PANEL));
        Handler.advance(10);
        eq(last.phase, Phase.STOPPED, "safety stop");
        eq(bot.calls.contains("stop"), true, "robot stopped");
        s.reset();
        eq(last.phase, Phase.SETUP, "reset");
        s.start(plan("식탁1", 2), null);
        s.stopByTeacher();
        eq(last.phase, Phase.STOPPED, "teacher stop");
        s.reset();
        s.start(plan("식탁1", 2), null);
        s.detach();
        eq(last.phase, Phase.STOPPED, "leave screen stops");
        Bot b2 = new Bot(); TableServingSession s2 = session(b2);
        s2.start(plan("식탁1", 2), null);
        b2.ready = false;
        for (RobotController.Listener l : new ArrayList<>(b2.ls)) l.onReadyChanged(false);
        eq(last.phase, Phase.STOPPED, "disconnect stop");
        System.out.println("PASS: safety / teacher / leave screen / disconnect stop");
    }

    static void particles() {
        eq(TableServingSession.ro("식탁1"), "식탁1로", "1 → 로");
        eq(TableServingSession.ro("식탁3"), "식탁3으로", "3 → 으로");
        eq(TableServingSession.ro("놀이방"), "놀이방으로", "받침 → 으로");
        eq(TableServingSession.ro("교사실"), "교사실로", "ㄹ → 로");
        eq(TableServingSession.ro("home base"), "home base(으)로", "영문");
        System.out.println("PASS: particles");
    }

    public static void main(String[] a) {
        fullRoute(); noHomeAndSkip(); idleHint(); moveFailRetryPauseResume(); validation(); stops(); particles();
    }
}
