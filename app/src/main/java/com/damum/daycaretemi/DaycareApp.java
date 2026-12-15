package com.damum.daycaretemi;

import android.app.Application;
import android.content.Context;

import com.damum.daycaretemi.meal.DeliveryBridge;
import com.damum.daycaretemi.robot.RobotController;
import com.damum.daycaretemi.safety.EmergencyMonitor;
import com.damum.daycaretemi.server.ControlChannel;

/**
 * 로봇은 하나 → RobotController도 앱 전체에 하나. 구현은 빌드(flavor)별 FlavorModule이 정한다.
 * 서버 명령 채널(ControlChannel)도 앱 전체에 하나: 앱이 켜지면 접속하고 끊기면 재접속한다.
 * 응급 감지(EmergencyMonitor)도 앱 전체에서 항상 켜져 있다: 어느 화면에 있든 SafetyEvent를 받는다.
 */
public class DaycareApp extends Application {

    private RobotController robot;
    private ControlChannel channel;
    private EmergencyMonitor emergency;

    @Override
    public void onCreate() {
        super.onCreate();
        robot = FlavorModule.createRobot(this);
        robot.start();
        emergency = new EmergencyMonitor(this, robot);
        emergency.start();
        channel = new ControlChannel(this, robot);
        // 서버 배식 명령(start_delivery) → 식탁 순회 배식 화면 확인 모드
        channel.setDeliveryHandler(new DeliveryBridge(this, robot));
        channel.start();   // local.properties 설정이 없으면 시작하지 않고 "설정 필요" 상태로 남음
    }

    public static RobotController robot(Context context) {
        return ((DaycareApp) context.getApplicationContext()).robot;
    }

    /** 응급 대응(울음 대응 세션 등). 화면은 cryResponse()에 리스너만 붙인다 */
    public static EmergencyMonitor emergency(Context context) {
        return ((DaycareApp) context.getApplicationContext()).emergency;
    }

    /** Activity에서는 onStart에서 addListener, onStop에서 removeListener만 한다. start()는 부르지 않는다. */
    public static ControlChannel channel(Context context) {
        return ((DaycareApp) context.getApplicationContext()).channel;
    }
}
