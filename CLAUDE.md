# 어린이집 보조 temi (팀 '담음')

한양대 ERICA 인공지능학과 캡스톤(5명). temi 로봇을 어린이집 보조 로봇으로 만든다.

## 기능과 담당
| # | 기능 | 담당 |
|---|---|---|
| 1 | 게임: 숨바꼭질, 영어 동작 게임 | 전진 |
| 2 | 부모 모니터링 + temi 원격 제어 | 허양은·박소민·박기용 |
| 3 | 식판 전달·배부 | 허양은·박소민·박기용 |
| 4 | 간식 배부 | 허양은·박소민·박기용 |
| 5 | 응급 상황 알림: 울음소리·비상 버튼 감지 → 이동 → 넘어진 자세 확인 → 알림음·빨간 화면·교사/원장 앱 알림 → 교사가 "테미, 괜찮아"로 해제 → 부모 앱에 확인 완료 알림 | 허양은·박소민·박기용 |
| 6 | 교사용 에이전틱 AI: 교사 음성 지시 → LLM이 계획 → temi 기능을 도구로 호출, 사고 기록·알림장 초안 작성 | 함승열 |

함승열 담당: **LLM 에이전트 서버**, **temi 카메라 → 노트북 MediaPipe 스트리밍 서버**(현재 `Temi_test_1`에 있음, 아래 참고).

## 설계 원칙 (반드시 지킬 것)
- **응급 대응(감지 → 알림)은 LLM을 거치지 않고 규칙으로 바로 실행한다.** LLM은 사고 기록 작성 같은 사후 작업만 한다.
- **부모에게 가는 메시지는 교사가 확인한 뒤에만 보낸다.**
- **아이 영상은 노트북에서만 처리하고 저장하지 않는다.** 영상·좌표 기록(`*.npz`)은 git에 올리지 않는다.

## 작업 규칙
- 아래 고정 버전·설정은 **팀(함승열) 허락 없이 올리거나 바꾸지 않는다.**
- 새 기능은 새 파일·새 모듈로 추가한다. 기존 동작을 바꿔야 하면 먼저 물어본다.
- 의존성 버전은 `gradle/libs.versions.toml`에만 적고 `app/build.gradle.kts`는 `libs.*`로 참조한다.
- **temi 기능은 항상 `RobotController`로만 쓴다.** `src/main`에서 `com.robotemi.sdk.*`(Robot 등)를 import하지 않는다.
  - temi SDK는 `temiImplementation`이라 main에서 쓰면 emulator 빌드가 컴파일 에러로 막는다.
- **새 temi 기능이 필요하면:** ① `RobotController`(인터페이스)에 메서드·이벤트 추가 → ② `TemiRobotController`(SDK 구현)와 ③ `FakeRobotController`(흉내 구현) **둘 다** 채운다 → ④ `assembleTemiDebug`와 `assembleEmulatorDebug` 둘 다 빌드되는지 확인한다.
- `RobotController`는 `DaycareApp`이 앱 전체에 하나만 만든다. Activity에서는 `DaycareApp.robot(this)`로 받아서 **onStart에서 `addListener`, onStop에서 `removeListener`만** 한다. `start()`는 Activity에서 부르지 않는다.
- 화면 흐름: 시작화면(`StartActivity`) → 메인화면(`MainActivity`) → 기능 화면. 하위 화면에는 상단 "← 뒤로" 버튼을 둔다(temi에는 Android 뒤로 버튼이 안 보임). 공통 색·스타일은 `res/values/colors.xml`, `themes.xml`(`TopBackButton`), 메뉴 카드는 `ui/MenuGrid`. 아이콘 이모지는 Android 6에서 보이는 Unicode 6.0까지만.
- 배식(메인 "배식" → `meal/ServingMenuActivity`): **식탁 순회(기본, `TableServingActivity` + `TableServingSession`)** / 가까운 친구에게(보조, 기존 `MealServingActivity`).
  - 식탁 순회(2026-12-08 결정, A안): 아이를 구분하지 않고 **저장된 식탁 위치를 순서대로 한 번씩만** 가서 중복 배식을 막는다. 설정 화면에서 temi 저장 위치 중 식탁을 가는 순서대로 누르고(번호, 다시 누르면 빠짐) 식탁마다 친구 수(1~30) → 출발. 마지막 설정은 SharedPreferences(`table_serving`)에 저장해 다음에 불러옴. 식탁 도착 → "고마워!" × 식탁 인원 → 다음 식탁 → (선택) home base로 복귀 → 끝. 선생님 '다음 식탁'(덜 받았어도/못 간 식탁 건너뛰기), '다시 가기'. 30초 동안 아무도 안 누르면 '다음 식탁' 안내. 이동 실패 1회 재시도 후·120초 초과 시 멈춤. 조심 주행을 못 켜면 출발 안 함. 멈춤·응급·연결 끊김·화면 이탈 시 정지. 같은 식탁 두 번 선택 불가. temi 실기기 미확인(식탁 위치 매핑 전).
  - 보조(기존): 선생님이 인원(1~30) 설정 → 완료 → `approachPerson()` → 도착 → 아이가 "고마워!" → 150° 돌아선 뒤 다음 아이 찾기. 받은 아이에게 다시 갈 수 있음(방금 받은 아이만 피함). 놓치면 2번 다시 찾고, 그래도 못 찾거나 45초 안에 못 가면 멈추고 선생님 "다시 찾기".
  - **서버 배식 명령 연동(2026-12-08)**: 선생님 AI "간식 배식해줘. 총 5명이야" → 서버 `start_delivery` → `CommandRunner`가 `LongTask`(`meal/DeliveryBridge`, DaycareApp이 연결)에 넘김 → `TableServingActivity`를 **확인 모드**로 열기("간식 배식을 시작할까요? 식탁 N곳 · M명 (경로)", 시작/취소). `tables`가 오면 그 식탁·인원(temi에 없으면 rejected), `count`만 오면 저장된 설정(`TablePlanStore`) 사용(식탁 1곳이면 인원=count, 여러 곳이면 합계 차이를 빨갛게 강조하고 −/+로 수정), 설정이 없으면 rejected("식탁 설정이 없어요"), 배식 중이면 BUSY. 서버로 `progress`(waiting_confirm → 식탁마다 serving) → `result`(completed: 식탁별 받은 수·건너뛴 식탁 / rejected: 취소·화면 이탈 / failed: 멈춤·응급·stop). 명령으로 채운 설정은 저장하지 않음. '가까운 친구에게'는 명령으로 열지 않음. 선생님 AI 단계 표시: "temi 화면에서 '시작'을 눌러 주세요" → "배식 중 (식탁 n/N · s/t명)" → "✓ 배식 완료 s / t명 (건너뛴 식탁: …)", 작업 조회 최대 20분. temi 실기기 미확인.
- AI 모드(메인 "AI 모드" → `ai/AiModeActivity`): **선생님 AI**(`TeacherAgentActivity`, PIN 잠금, temi_teacher 키로 `/agent/teacher`·`/robot/stop`·`/robot/jobs`) / **친구 테미**(`ChildChatActivity`, temi 키로 `/agent/child`) / 음성 인식 시험(`AsrTestActivity`). 서버 LLM 하나를 두 모드가 같이 씀(서버 `OLLAMA_NUM_PARALLEL` 기본 2).
  - 선생님 AI: 실행 단계는 `TeacherSteps`가 도구 이름 → 한국어(새 도구는 `describe`에 한 줄), 로봇 작업은 1초마다 `/robot/jobs/{id}` 조회(최대 5분), needs_teacher면 같은 입력란에서 답 → `session_id`로 이어 감(서버 메모리 10분, 404면 새 지시). 멈춤 버튼은 잠금과 무관하게 항상 보임: 로컬 `stopMovement`·`cancelSpeech` + 서버 `/robot/stop`(남은 명령 큐 비움). 부모 메시지 초안은 내용 없이 "교사 앱 승인 대기"만. 화면 이탈(onStop)·3분 무입력이면 다시 잠금, PIN 5번 틀리면 30초 잠금.
  - 친구 테미: alert가 와도 아이 화면엔 경고 없음(교사 알림은 서버). 5xx·네트워크 오류는 1초 뒤 1회 재시도 후 `AgentApi.FALLBACK_REPLY`. 새 말을 보내면 앞 요청 취소. 얼굴은 `TemiFaceView`(그림, 이모지 아님).
  - 두 화면 모두 `RobotBusyWatcher`로 "이동 중" 표시(로봇 goTo·다가가기 + 명령 채널의 미완료 명령).
  - 입력은 음성 중심: 큰 마이크 버튼(`VoiceInput`), 키보드는 '키보드로 입력' 뒤에. 선생님 AI는 인식 문장 2초 뒤 자동 전송(취소·다시 말하기, 되묻기 중이면 temi가 질문을 읽고 들음, 추천 지시도 같은 방식). 친구 테미는 인식 즉시 전송, 무음·실패면 "다시 말해 줄래?" 1회. 로봇 작업이 끝나면 답변 아래 "✓ 놀이방 도착"(`TeacherSteps.resultLine`, /robot/jobs 결과).
  - 멈춤 이후 명령 차단은 서버 정지 번호(stop epoch)로 처리됨(응답 `stopped=true`).
- 응급 대응은 메인화면 버튼이 아니라 `EmergencyMonitor`에서 항상 켜져 있다. 감지 이벤트는 어느 화면에서든 `SafetyEventBus`로 보낸다.
- **울음 대응(2026-12-15, 함승열, temi 실기기 미확인)** — 자세한 내용은 `docs/CRY_RESPONSE.md`. 팀원 노트북(Docker, 마이크 4개)의 울음 감지·방향 → `CryAudioLink`(`cry.serverUrl`이 ws://면 팀원 서버 WebSocket(172.20.10.2:8080, 경로·형식 팀원 확인 필요), http://면 분석기 `GET /api/cry` 1초 폴링, `kinder.cry.v2`, 판단은 `CrySignal`: `turn_by` 사용, conf<0.35·경고면 방향 없이) → `SafetyEvent.cry(방향)` → `CryResponseSession`: 방향 회전 → 카메라를 노트북 MediaPipe(`LandmarkStream` → `stream_server.py`)로 보내 `CryingCues`로 우는 모습 확인·가운데 맞추기 → `approachPerson` → 안부(말만, 아이 대답은 듣지 않음 — 클라우드 ASR) → 알람음·빨간 화면(`CryAlertActivity`) → 선생님 2초 길게 눌러 확인. 감지 후 45초 안에 무조건 알람, 해제 후 30초 새 울음 무시. 서버 `/events`에 `type: "cry"` 기록(rule_engine 키). 분석기 쪽 자동 회전(`doa_auto_turn`)은 꺼야 함(회전은 앱이 함). 명세: `TemiProject/소리_API_명세.md`.
- 서버 명령 채널 `ControlChannel`도 `DaycareApp`이 하나만 만들고 앱 시작 시 접속한다. Activity에서는 `DaycareApp.channel(this)`로 받아 onStart/onStop에서 `addListener`/`removeListener`만 한다.
- **아이 발화 원문은 로그(Logcat 포함)·파일에 남기지 않는다** (디버그 빌드도 글자 수·alert_level 같은 메타데이터만). 서버 명령의 speak 문장도 로그에 남기지 않는다.
- 서버 주소·키·장치 ID는 `local.properties`에만 둔다(커밋 안 됨). 코드·저장소에 키를 적지 않는다.
- 응급 감지 이벤트(울음·비상 버튼·넘어짐·해제 음성)는 `SafetyEventBus.get().post(SafetyEvent.now(...))`로 보낸다. 감지 출처와 무관하게 같은 경로로 들어오고, 응급 대응은 여기서 규칙으로 바로 실행한다(LLM 거치지 않음).

## 대상 기기와 고정 버전
temi 태블릿: **32비트 ARM(armeabi-v7a, RK3288), Android 6.0 (API 23)**

| 항목 | 값 | 이유 |
|---|---|---|
| MediaPipe `tasks-vision` | **0.10.21** | armeabi-v7a 네이티브 라이브러리를 포함하는 마지막 버전. 올리면 temi에서 크래시 |
| CameraX | **1.2.3** | 1.3+는 compileSdk 34 필요 |
| compileSdk / targetSdk | **33 / 33** | CameraX 1.2.x와 맞춤 |
| minSdk | **23** | temi |
| `desugar_jdk_libs` | 2.1.5 | MediaPipe가 쓰는 `java.util.Optional` 등 API 24 클래스를 API 23에서 사용 |
| temi SDK | 0.10.80 | `temiImplementation` (temi 빌드에만 포함) |
| OkHttp | 4.12.0 | 노트북 스트리밍 서버 WebSocket, EC2 에이전트 서버 HTTPS·WSS |
| appcompat / material / constraintlayout | 1.6.1 / 1.5.0 / 2.1.4 | compileSdk 33 호환 |
| AGP / Gradle | 9.4.1 / 9.6.0 | |
| Gradle 실행 JDK | 25 (`gradle/gradle-daemon-jvm.properties`, foojay 툴체인) | Android Studio JBR(25)로 빌드 |
| Java 소스/타깃 | 11 | |

MediaPipe·CameraX는 MainActivity에서 아직 쓰지 않지만, 온디바이스 Pose lite·카메라 옵션용으로 **의존성과 overrideLibrary를 유지**한다.

## 건드리면 안 되는 설정
- `app/build.gradle.kts`
  - `ndk { abiFilters += "armeabi-v7a" }` — temi는 32비트 ARM만
  - `androidResources { noCompress += "task" }` — `.task` 모델 압축 금지
  - `isCoreLibraryDesugaringEnabled = true` + `coreLibraryDesugaring(...)`
- `AndroidManifest.xml`
  - `<uses-sdk tools:overrideLibrary="com.google.mediapipe.tasks.vision,com.google.mediapipe.tasks.core" />` — MediaPipe AAR이 minSdk 24로 선언됨. temi 실기기에서 동작 확인함
  - `android:usesCleartextTraffic="true"` — 노트북 서버와 `ws://`(비암호화) 통신
  - `CAMERA`, `INTERNET` 권한
  - `<meta-data android:name="com.robotemi.sdk.metadata.SKILL" .../>` — temi 런처에 앱 표시
  - `android:name=".DaycareApp"` — RobotController 단일 인스턴스
  - `com.robotemi.sdk.metadata.PERMISSIONS` = `com.robotemi.permission.settings` — 감지 모드·주행 속도 설정에 필요한 SDK SETTINGS 권한
  - `com.robotemi.sdk.metadata.KIOSK` = true — 구형 런처 Detection Mode용. 선언만으로는 안 되고 temi 설정에서 이 앱을 Kiosk로 선택해야 함
  - 모든 Activity `screenOrientation="landscape"` — 회전으로 Activity가 재생성되면 진행 중인 게임이 중단되므로
- temi 빌드의 병합된 manifest에는 temi SDK가 넣는 `READ/WRITE_EXTERNAL_STORAGE` 권한과 `TemiSdkContentProvider`도 들어간다(정상).

## 폴더 구조 (현재)
```
Android/                         ← git 저장소 루트 (C:\Users\hamse\TemiProject\Android)
  app/                           temi 앱 (패키지 com.damum.daycaretemi, 앱 이름 "어린이집 temi")
    src/main/                    ← 두 빌드 공통. temi SDK import 금지
      java/com/damum/daycaretemi/
        DaycareApp.java            Application. RobotController·ControlChannel 1개씩 생성·start() → DaycareApp.robot(ctx), channel(ctx)
        StartActivity.java         시작화면(런처): 앱 이름 + "시작" → 메인화면. temi 연결 시 "안녕하세요"
        MainActivity.java          메인화면: 기능 카드(게임 / 배식 / AI). 기능 추가 = features()에 한 줄
                                   오른쪽 위 상태(temi·서버)를 길게 누르면 서버 연결 테스트 화면(교사용)
        GameMenuActivity.java      게임 화면: 숨바꼭질 / 기억·이야기 놀이 / 장난감 구조대. 게임 추가 = games()에 한 줄
        ui/MenuItem.java, ui/MenuGrid.java   메뉴 카드·격자 공통 (target이 null이면 "준비 중")
        meal/MealServingActivity.java  배식 화면: 선생님(간식 담기·인원 설정·완료) → 아이("고마워!") → 끝
        meal/ServingSession.java       배식(보조: 가까운 친구에게) 상태 머신 (Android 없음 → verification/에서 테스트)
        meal/ServingMenuActivity.java  배식 방식 선택: 식탁 순회 / 가까운 친구에게
        meal/TableServingActivity.java 식탁 순회 배식 화면 (식탁 고르기·인원·저장, 순회 중 고마워·다음 식탁)
        meal/TableServingSession.java  식탁 순회 상태 머신 (Android 없음 → verification/에서 테스트, 식탁별 받은 수·건너뜀)
        meal/TablePlanStore.java       식탁 순회 설정 저장 (SharedPreferences, 화면·DeliveryBridge 공용)
        meal/DeliveryBridge.java       서버 start_delivery ↔ 배식 화면 확인 모드 (progress·result)
        safety/EmergencyMonitor.java   응급 이벤트를 앱 전체에서 항상 받는 곳 (DaycareApp이 start). 울음 → CryResponseSession + 알람 화면. 비상 버튼·넘어짐은 아직 없음
        safety/CryResponseSession.java 울음 대응 상태 머신 (회전→카메라 확인→다가가기→안부→알람→확인, Android 없음 → verification/에서 테스트)
        safety/CryAlertActivity.java   울음 대응 화면 (주황/빨강 깜빡임, 선생님 2초 길게 눌러 확인, 뒤로 막음)
        safety/CryAudioLink.java       팀원 울음 서버 WebSocket(ws://, 재연결 3→30초) 또는 분석기 GET /api/cry 1초 폴링(http://)
        safety/CrySignal.java          kinder.cry.v2 → 새 울음·방향 판단 (event_id 중복, phase, conf·warn 거르기. verification/에서 테스트)
        safety/AlarmSound.java         알람음 (ToneGenerator STREAM_ALARM 반복)
        vision/CryingCues.java         MediaPipe 좌표 → 우는 모습 점수(표정·손→얼굴·고개 숙임) + 프레임 안정화 (verification/에서 테스트)
        vision/LandmarkStream.java     전면 카메라(Camera1, 미리보기 없음) → 노트북 stream_server.py(vision.streamUrl) → 좌표. 끝나면 reset
        server/EventReporter.java      POST /events (울음 detected·alerted·resolved, rule_engine 키, 5xx·네트워크 재시도)
        play/MemoryGameActivity.java   기억·이야기 놀이 화면 (5문제, 오프라인, 로봇 이동 없음, temi 연결 시 음성 안내)
        play/MemoryGame.java, OfflineMemoryPlanner.java, PlaySupportCoach.java   게임 규칙 (Android 없음 → verification/에서 테스트)
        cleanup/CleanupGameActivity.java  장난감 구조대: 사전 촬영 없이 "정리 상태 확인" 때 현재 화면 한 번만 분석 → 회색 바닥이 드러난 정도(추정) 75% 이상이면 성공. 화면에서 고개를 -20°(−25~−10°)로 내리고 나갈 때 0°로 복원. Camera1 NV21, 오프라인, 로봇 이동 없음, 영상 저장·전송 안 함
        cleanup/CleanupGameEngine.java, FloorAnomalyAnalyzer.java, CleanupAreaConfig.java   규칙·바닥 비교 (Android 없음 → verification/에서 테스트). CleanupCamera·CleanupFocusView는 화면용
        game/HideAndSeekGame.java      숨바꼭질 상태 머신 (Android UI 없음 → verification/에서 테스트)
        game/HideAndSeekActivity.java  숨바꼭질 화면 (layout/activity_hide_and_seek.xml)
        robot/RobotController.java     로봇 제어 인터페이스 (팀 공통)
        robot/BaseRobotController.java 리스너 관리·메인 스레드 전달 (두 구현 공통)
        safety/SafetyEvent.java        응급 이벤트 (type, source, timestamp, location?, confidence?, directionDeg? — temi 정면 0°, +왼쪽)
        safety/SafetyEventBus.java     앱 내부 이벤트 버스 (메인 스레드 전달)
        server/ServerConfig.java       BuildConfig(local.properties)의 서버 주소·키·장치 ID
        server/TrustedHttp.java        앱 공용 OkHttpClient: 시스템 저장소 + ISRG Root X1(res/raw) 신뢰, 호스트 검증 유지
        server/AgentApi.java           GET /health, POST /agent/child (연결 5초·읽기 15초, 대체 답변)
        server/AgentError.java         오류 분류: DNS / TLS / 401 / 403 / 시간 초과 / 5xx / 네트워크
        server/ControlChannel.java     wss /ws/temi 명령 채널: ack·ping/pong·재접속(3→30초)·최근 명령 20개
        server/CommandRunner.java      명령 큐 → RobotController (go_to·speak·stop, start_delivery → LongTask(배식 화면)·progress, start_game은 not_implemented)
        server/ConnectionTestActivity.java  서버 연결 테스트 화면 (메뉴)
        server/TeacherConfig.java      선생님 AI 키(agent.teacherApiKey)·PIN(ai.teacherPin)
        server/TeacherApi.java         POST /agent/teacher(읽기 75초)·/robot/stop, GET /robot/jobs/{id} (temi_teacher 키)
        ai/AiModeActivity.java         AI 모드 선택: 선생님 AI / 친구 테미 + 음성 인식 시험 버튼
        ai/TeacherAgentActivity.java   선생님 AI (PIN, 지시·추천 지시, 단계 목록, 되묻기 답, 멈춤, 다시 시도)
        ai/TeacherStep.java, TeacherSteps.java   단계 표시 규칙 (Android 없음 → verification/에서 테스트)
        ai/ChildChatActivity.java      친구 테미 (큰 글씨·얼굴·추천 질문·생각 중·대체 답변)
        ai/TemiFaceView.java           테미 얼굴 그림 (IDLE/THINKING/SPEAKING)
        ai/RobotBusyWatcher.java       "이동 중" 표시 (AI 모드 두 화면 공통)
        ai/AsrTestActivity.java        음성 인식 시험 (askQuestion → onAsrResult, 한국어 여부 표시, 로그 금지)
      res/raw/isrg_root_x1.pem   Let's Encrypt ISRG Root X1 (SHA-256 지문은 파일 머리·TrustedHttp에)
      keepRules/rules.keep       R8 keep 규칙 (AGP 9 방식, 기존 proguard-rules.pro 역할)
      res/layout/activity_main.xml   상태 텍스트 + 기능 버튼 + dev_container(빌드별 영역)
      res/drawable-nodpi/pic_*.png   기억 놀이 그림 17개
    src/temi/                    ← temi 빌드에만
      java/.../FlavorModule.java       createRobot → TemiRobotController, attachDevTools → 없음
      java/.../robot/TemiRobotController.java   temi SDK 구현
    src/emulator/                ← emulator 빌드에만
      java/.../FlavorModule.java       createRobot → FakeRobotController, attachDevTools → DevPanel
      java/.../robot/FakeRobotController.java   흉내 구현 (Logcat FakeRobot + 화면 로그)
      java/.../dev/DevPanel.java       오른쪽 위 시뮬레이션 버튼 + 하단 로그
      java/.../dev/DevLog.java
      res/layout/dev_panel.xml, res/values/dev_styles.xml
  docs/HIDE_AND_SEEK_GUIDE.md    숨바꼭질 사용·안전 가이드 (전진), docs/HIDE_AND_SEEK_NOTES.md 변경 기록
  docs/CRY_RESPONSE.md           울음 대응 흐름·팀원 서버 연결 규격(제안)·실기기 확인 목록
  verification/                  JVM 테스트 (Android stub): 숨바꼭질, 명령 큐, 기억 놀이, 배식, 식탁 순회, AI 모드 단계 표시, 장난감 구조대, 울음 대응. `bash verification/run.sh` (JBR의 javac 필요)
  gradle/libs.versions.toml      모든 의존성 버전 (단일 출처)
  gradle/gradle-daemon-jvm.properties   Gradle JDK 25 툴체인
  CLAUDE.md
```
`FlavorModule`은 `src/temi`와 `src/emulator`에 **같은 이름·같은 메서드 시그니처**로 하나씩 있다. Gradle이 빌드에 맞는 쪽만 컴파일해서 구현이 정해진다.

## 빌드 종류 (productFlavors `device`)
| | **temi** (기본값) | **emulator** |
|---|---|---|
| 용도 | temi 실기기 | 에뮬레이터·폰에서 UI 개발 (temi 없이) |
| temi SDK | 포함 (`temiImplementation`) | **없음** |
| RobotController | `TemiRobotController` | `FakeRobotController` |
| 개발 패널 | 없음 | 있음 (로그 접기, 응급 이벤트 4개(울음은 누를 때마다 방향 90°/-90°/180°/0°), 사람 감지, 이동/회전, 다가가기 놓침, 정지, 로그) |
| APK | `app/build/outputs/apk/temi/debug/app-temi-debug.apk` | `app/build/outputs/apk/emulator/debug/app-emulator-debug.apk` |

- emulator 빌드에 temi SDK를 넣지 않는 이유: SDK는 앱 시작 시 `TemiSdkContentProvider`로 temi 런처에 붙는데, 실패하면(`bindService=false`) `Process.killProcess`로 **앱을 강제 종료**한다 → temi가 아닌 기기에서는 흰 화면 재시작 반복.
- Android Studio: **Build Variants** 창에서 `temiDebug` / `emulatorDebug` 선택 후 Run.
- 에뮬레이터 AVD는 **32비트 ARM 번역을 지원하는 이미지**여야 설치됨 (예: API 30 Google APIs x86_64 — abilist에 `armeabi-v7a` 있음. API 37 이미지는 없음).

FakeRobotController 동작: 0.5초 뒤 연결됨 / goTo 2초 뒤 COMPLETE(없는 위치는 ABORT) / turnBy 1초 뒤 COMPLETE / approachPerson 0.7초 뒤 APPROACHING, 2.5초 뒤 ARRIVED(개발 패널 "다가가기 놓침" → LOST) / speak 글자 수×150ms(최소 0.8s) 뒤 COMPLETED / askQuestion: SPEAKING → LISTENING → 2초 뒤 예시 문장 3개를 돌아가며 onAsrResult → IDLE / 이동 중 stopMovement → ABORT / 위치 목록 `["home base", "블록 코너", "식탁", "교사 책상", "놀이방"]`.

## 빌드·설치
```bash
# JDK: Android Studio 내장 JBR 사용
export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr"     # Git Bash
# $env:JAVA_HOME="C:\Program Files\Android\Android Studio\jbr"     # PowerShell

./gradlew assembleTemiDebug       # temi 실기기용
./gradlew assembleEmulatorDebug   # 에뮬레이터용
./gradlew assembleDebug           # 둘 다
```
`local.properties`(sdk.dir)는 git에 없음 — Android Studio가 자동 생성하거나 직접 `sdk.dir=C\:\\Users\\<사용자>\\AppData\\Local\\Android\\Sdk` 작성.
에이전트 서버 항목(`agent.baseUrl`, `agent.apiKey`, `temi.deviceId`, 선생님 AI용 `agent.teacherApiKey`·`ai.teacherPin`, 울음 대응용 `cry.serverUrl`·`vision.streamUrl`·`agent.ruleEngineApiKey`)도 여기에 추가 → BuildConfig로 주입 (`local.properties.example` 참고, 바꾸면 다시 빌드). ⚠ 키는 APK 안 BuildConfig에 평문으로 들어가므로 APK를 밖에 배포하지 않는다.

temi에 설치 (adb는 와이파이 연결):
```bash
adb connect <temi IP>:5555
adb install -r app/build/outputs/apk/temi/debug/app-temi-debug.apk
adb shell am start -S -n com.damum.daycaretemi/.StartActivity
adb logcat -s DaycareTemi TemiRobot     # "onRobotReady: true", "onReadyChanged: true" 확인
```
에뮬레이터: `app-emulator-debug.apk`를 같은 방식으로 설치, `adb logcat -s DaycareTemi FakeRobot SafetyEvent`.

## temi SDK 0.10.80 확인 메모
- 사람 감지: `OnDetectionStateChangedListener` (IDLE=0, LOST=1, DETECTED=2) → `onPersonDetected(true/false)` (IDLE도 false). **`setDetectionModeOn(true, 1.5f)`를 켜야** 이벤트가 오고, 이건 **SDK SETTINGS 권한**이 있어야 함. TemiRobotController는 연결 시 권한이 있으면 켜고, 없으면 `requestDetectionPermission()`(교사 버튼)으로 temi 권한 창을 띄움 → `onDetectionConfigurationChanged`. **temi 실기기 확인(2026-11-17): temi 설정 → 홈 화면 → 기본 화면을 이 앱으로 지정해야 감지 이벤트가 옴** (안 하면 `setDetectionModeOn`이 에러 없이 무시되고 `isDetectionModeOn()=false`). 설정에 "Kiosk" 메뉴는 없음. 진단: `adb logcat -s TemiRobot`의 `diag:` 줄.
- 주행 설정: `setGoToSpeed(SpeedLevel)`, `setNavigationSafety(SafetyLevel)` (SLOW/MEDIUM/HIGH/DEFAULT, SETTINGS 권한 필요, temi 시스템 설정에 남음). `RobotController.setCautiousNavigation(true/false)`로 감쌌음 — 켜기 전 값을 기억했다가 false 때 되돌림. `goTo()` 자체는 속도를 바꾸지 않음. 실기기에서 켜기/복원 동작 확인.
- TTS 취소: `cancelAllTtsRequests()` → `cancelSpeech()`.
- 사람에게 다가가기(배식): `beWithMe()`(따라가기 모드, 상태 search/start/calculating/track/obstacle detected/abort) + `OnDetectionDataChangedListener`(DetectionData: distance·angle·isDetected). `RobotController.approachPerson()`으로 감쌈 — 감지 거리 0.9m 이하 1초 유지 시 `stopMovement()` + ARRIVED, abort → LOST. **temi 실기기 미확인**: DetectionData는 감지 모드(SETTINGS 권한)가 켜져 있어야 올 것으로 보이고, 안 오면 도착 판정 없이 계속 따라감(아이가 "고마워!"를 누르면 멈춤). 따라가기 속도가 `setGoToSpeed`의 영향을 받는지도 미확인.
- 음성 인식(ASR): `RobotController.askQuestion(prompt)`/`finishConversation()` + `Listener.onAsrResult(String)`·`onWakeup()`·`onConversationViewChanged(bool)`·`onConversationStatus(...)`로 감쌈. 화면은 `ai/VoiceInput`(상태 직접 관리, 15초 제한, temi 대화 막대가 결과 없이 닫히면 1.5초 뒤 실패, 취소 직후 3초 안 결과는 버림). **SDK 0.10.80에는 인식 언어 지정 API 없음 → 시스템 언어(temi는 ko-KR)를 따름.** 인식 원문은 로그 금지(글자 수만).
  - 2026-12-01 temi 실기기 확인: askQuestion → 약 4~5초 뒤 onAsrResult(한국어) 옴. `onConversationStatusChanged`는 안 옴(문서: OVERRIDE_CONVERSATION_LAYER 선언 Kiosk 앱만) → 대신 `onConversationAttaches`(대화 막대 표시) 사용. **manifest `OVERRIDE_NLU` 없으면 temi 기본 NLU가 끼어들어 "…의 의미를 찾지 못했습니다"를 띄우고 "헤이 테미" 인식 결과가 앱에 안 옴 → 추가함**(앱이 Kiosk로 떠 있는 동안 temi 자체 대답 꺼짐). 선생님 AI에서 마이크 → "놀이방으로 가줘" → 이동 성공 확인.
  - ⚠ **temi ASR은 클라우드**: 런처(com.roboteam.teamy.usa)에 Google Cloud Speech `StreamingRecognize` 클라이언트·Dialogflow·Azure TTS·Alexa AVS 포함, 기기 내 인식 엔진 없음. 듣기 시작 순간 Google(1e100.net) 연결, 안내 말할 때 Microsoft Azure 연결 관찰. SDK 문서·개인정보처리방침에는 언급 없음. 아이 목소리가 외부로 나가므로 친구 테미 음성 입력 사용은 팀 결정 필요(동의 / 아이 화면 음성 끄기 / OVERRIDE_STT + 자체 인식).
- 기타 참고: `addOnUserInteractionChangedListener(boolean)`, `addOnDetectionDataChangedListener(DetectionData)`, `showAlertNotification`, `setKioskModeOn` 등.

### 모델 파일 (`*.task`, git 제외)
필요해지면 `app/src/main/assets/`에 넣는다. `C:\Users\hamse\Temi_test_1\app\src\main\assets\`에서 복사하거나 MediaPipe 공식 모델 페이지에서 받는다.
- `holistic_landmarker.task` (13.7MB), `pose_landmarker_lite.task` (5.8MB)

## 에이전트 서버 (EC2) 연동
- 서버 저장소: `C:\Users\hamse\TemiProject\Server` — 규격 문서 `docs/temi_api.md`(HTTP), `docs/control_protocol.md`(명령 채널 v1).
- 주소 `https://temi-domain.duckdns.org` (Caddy + Let's Encrypt). 인증 헤더 `X-API-Key`(temi 역할 키), 명령 채널은 `X-Device-Id`도.
- **TLS (2026-11-17 temi 실기기 확인):** temi(Android 6) 시스템 저장소(158개)에 ISRG Root X1이 없음(`6187b673.0` 없음). network_security_config는 API 24부터라 못 씀 → `TrustedHttp`가 시스템 + `res/raw/isrg_root_x1.pem`을 함께 신뢰. 서버 체인: leaf(ECDSA) ← YE2 ← Root YE ← ISRG Root X2 ← X1(교차 서명). temi는 TLS 1.2(ECDHE-ECDSA-AES128-GCM)로 접속. `/health` 성공 확인.
- 명령 채널: 앱 시작 시 접속, 끊기면 3초부터 2배씩 최대 30초 재접속, welcome 받으면 3초로 초기화. **close 4000(다른 연결로 교체)·HTTP 401/403이면 재접속 안 함** (규격 문서는 4000도 재접속이라고 되어 있으나 팀 결정으로 안 함 — 같은 ID 앱 두 개가 서로 끊는 반복 방지). 연결 테스트 화면의 "다시 연결"로 수동 재시도.
- 명령 규칙: 받자마자 ack, 큐에서 하나씩, failed/rejected면 남은 명령 rejected("앞 명령 실패로 취소"), stop은 즉시(정지 → stop completed → 하던 명령 failed → 큐 rejected). 끊기면 결과 없이 잊음. 위치 이름은 대소문자 무시. go_to 120초·speak 30초 기본 제한 시간(서버 timeout_s 우선), 시간 초과 시 이동/말하기 정지 후 failed. 큐 규칙은 `verification/test/CommandRunnerScenarios.java`로 시험.
- 아직 안 한 것: `start_game`(숨바꼭질도 교사의 화면 확인이 필요해 원격 시작 안 함) → rejected("not_implemented"). `start_delivery`는 확인 창 방식으로 구현(위 배식 참고), `progress` 메시지 보냄. 아이 대화 화면에서 start_game·stop만 허용하는 제한, 5xx·네트워크 오류 1회 재시도는 미구현.

## 네트워크
- 노트북과 temi가 다른 서브넷이었음 (노트북 172.17.69.x / temi 172.17.71.x).
- 노트북 Windows 방화벽에서 TCP **8765** 인바운드 허용.

## 참고 환경: `C:\Users\hamse\Temi_test_1` (읽기 전용 — 수정 금지, git 아님)
지난 세션의 temi–노트북 연결·MediaPipe 테스트 프로젝트. 이 저장소의 빌드 설정은 여기서 가져왔다.
- `OnDeviceTestActivity`: 태블릿 온디바이스 추론 테스트(Holistic / Pose lite × CPU / GPU). 사람이 잡히면 Holistic ≈ 2 FPS → 노트북 처리로 결정
- `StreamingActivity`: 카메라 → JPEG → WebSocket → 노트북 → 좌표 오버레이. 기본 카메라는 **구형 Camera API1**(`LegacyCameraSource`, CameraX는 temi에서 ~15fps 한계), `--es cam camerax`로 CameraX
  - 실행: `am start -S -n com.example.temi_test_1/.StreamingActivity --es server ws://<노트북IP>:8765`
  - 기본 서버 주소가 `ws://172.17.69.67:8765`로 하드코딩됨
- `TiltController`: 머리 틸트(-25~55°), `am broadcast -a com.example.temi_test_1.TILT --ei angle 10`
- `server/stream_server.py`, `server/test_client.py`

### 스트리밍 서버 (`Temi_test_1/server/stream_server.py`)
- 환경: conda `mediapipe_env` (`C:\Users\hamse\anaconda3\envs\mediapipe_env`) — Python 3.10.19, mediapipe 0.10.21, numpy 1.26.4, opencv 4.11.0, websockets 15.0.1 (requirements 파일 없음)
- 실행: `python server/stream_server.py` (옵션 `--host 0.0.0.0` `--port 8765` `--model-complexity 0` `--save-dir server/recordings` `--save-on-exit`)
- 처리: legacy `mp.solutions.holistic`(Tasks API 아님). 최신 프레임 1장만 처리하고 밀린 프레임은 버림. 이미지는 저장하지 않음
- 프로토콜 (WebSocket, 최대 8MB, ping 10s):
  - `/stream` temi→서버 **바이너리**: 18바이트 big-endian 헤더 `seq u32 | captureTs i64 (temi uptime ms) | rotation u16 | width u16 | height u16` + JPEG (반전 안 한 원본)
  - `/stream` temi→서버 **텍스트**: `{"cmd":"save"}` → `{"type":"saved","path","frames"}` / `{"cmd":"reset"}` → `{"type":"reset"}`
  - `/stream` 서버→temi 결과:
    ```
    {"type":"result","seq","ts","w","h","proc_ms","infer_ms","lh","rh",
     "pose":[x0,y0,…33점],"face":[눈썹·눈·입 부분집합],"left":[21점],"right":[21점],
     "srv":{"recv","dropped","proc_fps"}}
    ```
    좌표는 정규화(0~1) xy 평탄 배열, 미검출 부위는 `null`. left/right는 사람 기준.
  - `/bench`: 대역폭 측정 (바이너리 수신 후 `"up_done"` → `up_result`, `"down"` → 10초 송신 후 `down_done`)
- ⚠ 좌표는 메모리에 누적되고 `save`/`--save-on-exit` 시 `server/recordings/*.npz`로 저장됨 — 실사용 시 저장 정책 결정 필요
- 로컬 점검: `python server/test_client.py --url ws://127.0.0.1:8765 --frames 60 --bench` (save도 보내서 npz 1개 생성됨)
- 측정값(로컬): RTT 평균 ~30ms, 처리 ~18ms

## 참고: 이전 LLM 서버
`C:\Users\hamse\TemiProject\Server` — SonEum 수어 번역 서버 (github.com/MobileRobot-SonEum/Server). FastAPI + 제공자 어댑터(`app/translators/providers.py`). 에이전트 서버 구조 재사용 후보.
