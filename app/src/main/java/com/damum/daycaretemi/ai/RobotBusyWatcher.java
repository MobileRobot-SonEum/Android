package com.damum.daycaretemi.ai;

import com.damum.daycaretemi.robot.RobotController;
import com.damum.daycaretemi.server.ControlChannel;

import java.util.List;

/**
 * temi가 지금 움직이거나 서버 명령을 실행 중인지 화면에 보이기 위한 감시자 (AI 모드 두 화면 공통).
 * <ul>
 *   <li>로봇 이벤트: goTo·다가가기 진행 중이면 "이동 중"</li>
 *   <li>서버 명령 채널: 받은 명령이 아직 끝나지 않았으면 "이동 중"(go_to) / "말하는 중"(speak) / "명령 실행 중"</li>
 * </ul>
 * Activity의 onStart에서 {@link #attach}, onStop에서 {@link #detach}. 콜백은 메인 스레드.
 */
public final class RobotBusyWatcher {

    public interface Callback {
        /** label이 null이면 쉬는 중 */
        void onBusyChanged(String label);
    }

    private final RobotController robot;
    private final ControlChannel channel;
    private final Callback callback;

    private String movingTo;        // goTo 진행 중인 장소
    private boolean approaching;
    private String commandLabel;    // 서버 명령 실행 중 표시
    private String lastLabel;

    private final RobotController.Listener robotListener = new RobotController.Listener() {
        @Override
        public void onGoToStatus(String location, RobotController.MoveStatus status, String detail) {
            boolean done = status == RobotController.MoveStatus.COMPLETE || status == RobotController.MoveStatus.ABORT;
            movingTo = done ? null : location;
            render();
        }

        @Override
        public void onApproachStatus(RobotController.ApproachStatus status) {
            approaching = status != RobotController.ApproachStatus.ARRIVED && status != RobotController.ApproachStatus.LOST;
            render();
        }
    };

    private final ControlChannel.Listener channelListener = new ControlChannel.Listener() {
        @Override
        public void onCommandsChanged(List<ControlChannel.CommandLog> recent) {
            commandLabel = null;
            // 가장 오래된 미완료 명령 = 지금 실행 중인 것 (목록은 최신이 앞)
            for (int i = recent.size() - 1; i >= 0; i--) {
                ControlChannel.CommandLog c = recent.get(i);
                if (!"received".equals(c.status)) continue;
                switch (c.action) {
                    case "go_to": commandLabel = "이동 중"; break;
                    case "speak": commandLabel = "말하는 중"; break;
                    case "stop": commandLabel = "멈추는 중"; break;
                    case "start_delivery": commandLabel = "배식 중"; break;
                    default: commandLabel = "명령 실행 중";
                }
                break;
            }
            render();
        }
    };

    public RobotBusyWatcher(RobotController robot, ControlChannel channel, Callback callback) {
        this.robot = robot;
        this.channel = channel;
        this.callback = callback;
    }

    public void attach() {
        robot.addListener(robotListener);
        channel.addListener(channelListener);
    }

    public void detach() {
        robot.removeListener(robotListener);
        channel.removeListener(channelListener);
    }

    /** 지금 표시 중인 문구 (쉬는 중이면 null) */
    public String label() {
        return lastLabel;
    }

    private void render() {
        String label;
        if (movingTo != null) label = "이동 중 · " + movingTo;
        else if (approaching) label = "이동 중 · 친구에게";
        else label = commandLabel;
        if (label == null ? lastLabel == null : label.equals(lastLabel)) return;
        lastLabel = label;
        callback.onBusyChanged(label);
    }
}
