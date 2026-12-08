import android.os.Handler;
import android.os.SystemClock;
import com.damum.daycaretemi.meal.ServingSession;
import com.damum.daycaretemi.meal.ServingSession.Phase;
import com.damum.daycaretemi.robot.RobotController;
import com.damum.daycaretemi.safety.SafetyEvent;
import com.damum.daycaretemi.safety.SafetyEventBus;
import java.util.*;

/** 배식 흐름 시험: 인원 설정 → 다가가기 → 고마워 → 돌아서기 → 다음 아이 … → 끝. */
public final class ServingScenarios {
    static class Bot implements RobotController {
        final List<Listener> ls = new ArrayList<>();
        final List<String> calls = new ArrayList<>();
        boolean ready = true;
        public void start() {}
        public boolean isReady() { return ready; }
        public void speak(String t) { calls.add("speak"); }
        public void cancelSpeech() { calls.add("cancelSpeech"); }
        public void goTo(String l) { calls.add("goTo"); }
        public void setCautiousNavigation(boolean on) { calls.add("cautious:" + on); }
        public void turnBy(int d) { calls.add("turn:" + d); }
        public void tiltHead(int d) {}
        public void stopMovement() { calls.add("stop"); }
        public void approachPerson() { calls.add("approach"); }
        public void stopApproach() { calls.add("stopApproach"); }
        public void askQuestion(String prompt) {}
        public void finishConversation() {}
        public List<String> getLocations() { return Collections.emptyList(); }
        public void requestDetectionPermission() {}
        public boolean isDetectionConfigured() { return true; }
        public String detectionStatus() { return ""; }
        public void addListener(Listener l) { ls.add(l); }
        public void removeListener(Listener l) { ls.remove(l); }
        void approach(ApproachStatus s) { for (Listener l : new ArrayList<>(ls)) l.onApproachStatus(s); }
        void turned() { for (Listener l : new ArrayList<>(ls)) l.onTurnStatus(MoveStatus.COMPLETE); }
        long count(String c) { return calls.stream().filter(c::equals).count(); }
    }

    static ServingSession.Snapshot last;
    static ServingSession session(Bot bot) {
        Handler.reset();
        last = null;
        ServingSession s = new ServingSession(bot, st -> last = st);
        s.attach();
        return s;
    }
    static long t = 10_000;
    static void thank(ServingSession s) { t += 5_000; s.thankYou(t); }
    static void eq(Object a, Object e, String why) { if (!Objects.equals(a, e)) throw new AssertionError(why + ": " + a + " != " + e); }

    static void fullRound() {
        Bot bot = new Bot(); ServingSession s = session(bot);
        eq(last.phase, Phase.SETUP, "starts in setup");
        s.start(3);
        eq(last.phase, Phase.SEARCHING, "searching after 완료");
        eq(bot.count("approach"), 1L, "approach called");
        eq(bot.calls.contains("cautious:true"), true, "cautious on");
        bot.approach(RobotController.ApproachStatus.APPROACHING);
        eq(last.phase, Phase.APPROACHING, "approaching");
        bot.approach(RobotController.ApproachStatus.ARRIVED);
        eq(last.phase, Phase.ARRIVED, "arrived");
        eq(last.canThank(), true, "can thank");
        thank(s);
        eq(last.served, 1, "one served");
        eq(last.phase, Phase.TURNING, "turning away");
        eq(bot.calls.contains("turn:150"), true, "turn away 150");
        bot.turned();
        eq(last.phase, Phase.SEARCHING, "next search after turn");
        eq(bot.count("approach"), 2L, "approach again");
        // 두 번째: 도착 판정 전(다가가는 중)에 아이가 먼저 눌러도 받아 줌
        bot.approach(RobotController.ApproachStatus.APPROACHING);
        thank(s);
        eq(last.served, 2, "thank while approaching counts");
        Handler.advance(6_000);   // 회전 완료 이벤트가 안 와도 시간 초과로 다음 찾기
        eq(last.phase, Phase.SEARCHING, "turn timeout continues");
        bot.approach(RobotController.ApproachStatus.ARRIVED);
        thank(s);
        eq(last.phase, Phase.FINISHED, "finished after 3");
        eq(last.served, 3, "all served");
        eq(bot.calls.get(bot.calls.size() - 2), "cautious:false", "cautious restored on finish");
        s.reset();
        eq(last.phase, Phase.SETUP, "reset to setup");
        System.out.println("PASS: serve 3 children (arrive / thank / turn / finish)");
    }

    static void doubleTapAndWrongPhase() {
        Bot bot = new Bot(); ServingSession s = session(bot);
        s.start(5);
        s.thankYou(t += 5_000);
        eq(last.served, 0, "thank ignored while searching");
        bot.approach(RobotController.ApproachStatus.ARRIVED);
        t += 5_000;
        s.thankYou(t);
        s.thankYou(t + 300);   // 두 번 눌림
        eq(last.served, 1, "double tap counted once");
        System.out.println("PASS: double tap / thank only when near");
    }

    static void lostRetryThenPauseResume() {
        Bot bot = new Bot(); ServingSession s = session(bot);
        s.start(2);
        bot.approach(RobotController.ApproachStatus.LOST);
        eq(last.phase, Phase.SEARCHING, "retry 1 scheduled");
        Handler.advance(2_000);
        eq(bot.count("approach"), 2L, "retry 1");
        bot.approach(RobotController.ApproachStatus.LOST);
        Handler.advance(2_000);
        eq(bot.count("approach"), 3L, "retry 2");
        bot.approach(RobotController.ApproachStatus.LOST);
        eq(last.phase, Phase.PAUSED, "paused after retries");
        s.resume();
        eq(last.phase, Phase.SEARCHING, "teacher resume");
        eq(bot.count("approach"), 4L, "approach after resume");
        Handler.advance(45_000);
        eq(last.phase, Phase.PAUSED, "approach timeout pauses");
        System.out.println("PASS: lost → retry ×2 → pause → resume / timeout");
    }

    static void stopAndSafety() {
        Bot bot = new Bot(); ServingSession s = session(bot);
        s.start(4);
        bot.approach(RobotController.ApproachStatus.ARRIVED);
        thank(s);
        s.stopByTeacher();
        eq(last.phase, Phase.STOPPED, "teacher stop");
        eq(bot.calls.contains("stop"), true, "robot stopped");
        bot.turned();
        eq(last.phase, Phase.STOPPED, "late turn event ignored");

        s.reset();
        s.start(4);
        SafetyEventBus.get().post(SafetyEvent.now(SafetyEvent.Type.EMERGENCY_BUTTON, SafetyEvent.Source.DEV_PANEL));
        Handler.advance(10);
        eq(last.phase, Phase.STOPPED, "safety event stops serving");

        s.reset();
        s.start(4);
        s.detach();
        eq(last.phase, Phase.STOPPED, "leaving screen stops");
        System.out.println("PASS: stop / safety event / leave screen");
    }

    static void guards() {
        Bot bot = new Bot(); ServingSession s = session(bot);
        s.start(0);
        eq(last.phase, Phase.SETUP, "0 children rejected");
        bot.ready = false;
        s.start(3);
        eq(last.phase, Phase.SETUP, "not ready rejected");
        eq(bot.count("approach"), 0L, "no movement");
        System.out.println("PASS: invalid count / robot not ready");
    }

    public static void main(String[] args) {
        fullRound();
        doubleTapAndWrongPhase();
        lostRetryThenPauseResume();
        stopAndSafety();
        guards();
    }
}
