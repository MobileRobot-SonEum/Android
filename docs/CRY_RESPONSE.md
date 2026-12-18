# 울음 대응 (응급 기능 5 — 울음 부분)

> 상태: **temi 실기기 미확인 (2026-12-15)**. 에뮬레이터 빌드와 JVM 시험(`verification/test/CryResponseScenarios.java`)만 통과했습니다.
> 울음 정보는 팀원 SoundSense(`kinder.cry.v2`, `SoundSense/docs/소리_API_명세.md`)에서 받습니다. SoundSense 실물과는 아직 연결해 보지 않았습니다.

## 전체 흐름

```
[팀원 노트북 SoundSense] INMP441 ×4 → ESP32 ─(공유기, UDP 5005)→ 울음 판별(YAMNet) + 방향(GCC-PHAT)
        │  temi가 ws://<팀원 노트북>:8081/ws/cry 에 붙어 받음 (kinder.cry.v2, temi는 -theta로 회전)
        ▼
temi 앱  CryAudioLink(CrySignal) → SafetyEventBus(CRY_DETECTED, 방향) → EmergencyMonitor → CryResponseSession
        │  (같은 이벤트로 배식·숨바꼭질 등은 스스로 멈춤)
        ├─ 1. 소리 방향으로 회전 (turnBy, 15° 미만이면 안 돎), 고개 -5°
        ├─ 2. 카메라 → 노트북 MediaPipe(stream_server.py) → 좌표 → CryingCues로 "우는 모습" 판별
        │      · 최근 5프레임 중 3프레임이 우는 모습이면 확정
        │      · 아이가 화면 가운데가 아니면 작게 돌아서 맞춤 (최대 3번)
        │      · 8초 동안 아무도 없으면 +45°, -45° 쪽도 살펴봄 → 그래도 없으면 바로 알람
        │      · 우는 모습은 아니어도 사람이 계속 보이면 그 친구에게 가서 살핌
        │      · 카메라를 못 쓰면(설정 없음·권한 없음·연결 실패) 그 방향의 가장 가까운 사람에게 감
        ├─ 3. 다가가기 (approachPerson = temi 사람 감지·따라가기, 0.9m에서 멈춤, 30초 제한)
        ├─ 4. 안부: "괜찮아? 많이 속상했구나. 선생님을 불러 줄게." (말만 함, 아이 대답은 듣지 않음)
        ├─ 5. 알람: 경보음 반복 + 빨간 깜빡임 화면 + "선생님! 여기 우는 친구가 있어요. 와 주세요." (20초마다)
        └─ 6. 선생님이 화면 버튼을 2초 길게 누름 → 모두 멈춤, 고개 0°, 30초 동안 새 울음 무시

어느 단계에서 막혀도 감지 후 45초가 지나면 바로 알람. temi 연결이 끊겨도 태블릿 알람은 울림.
서버(EC2) /events 에 detected → alerted → resolved 기록 → 해제 시 사고 보고서 초안·부모 알림 초안(교사 승인 대기).
```

화면(`CryAlertActivity`)은 어느 화면에 있든 위로 뜹니다. 찾는 중에는 주황, 알람 중에는 빨강 깜빡임. 뒤로 가기는 막았습니다(아이가 끄지 못하게).
선생님은 알람 전에도 확인 버튼으로 끝낼 수 있습니다(이 경우 서버에는 `alerted` 없이 `resolved`만 감).

### 결정 사항 (2026-12-15)
- 우는 아이 판별은 **노트북 MediaPipe**(아이 영상은 노트북에서만 처리 원칙).
- 안부는 **말만** 한다. temi 음성 인식은 Google 클라우드라 아이 음성이 밖으로 나가므로 아이 대답은 듣지 않는다.
- 알람 해제는 **화면 버튼 길게 누르기**(음성 "테미, 괜찮아" 해제는 하지 않음).
- 서버 `/events`에 기록을 **보낸다**(`type: "cry"`).

## SoundSense(팀원 울음 방향 인식)와의 연결 — `kinder.cry.v2`

명세: `TemiProject/SoundSense/docs/소리_API_명세.md` (레포 github.com/MobileRobot-SonEum/SoundSense, 박기용).
**SoundSense는 센서다** — 울음·방향만 알려 주고 로봇을 돌리지 않는다. 회전부터 알람까지는 temi 앱이 한다.

**망 구성 (2026-12-18):** 공유기 하나(`Moroi`, 192.168.1.x)에 ESP32·팀원 노트북(SoundSense)·내 노트북(MediaPipe)·temi를 모두 연결.
ESP32는 SoundSense가 뿌리는 `KASRV` 브로드캐스트로 서버를 스스로 찾는다(팀원이 ESP32에 `WIFI <ssid> <pass>`를 한 번 넣음).
노트북들은 공유기에서 IP를 고정(DHCP 예약)해 두는 것이 좋다 — 주소가 temi 빌드에 들어가므로 바뀌면 다시 빌드해야 한다.

- temi `local.properties`: `cry.serverUrl=ws://<팀원 노트북 IP>:8081/ws/cry` (또는 `http://<팀원 노트북 IP>:8080` → `GET /api/cry` 1초 폴링)
- 팀원 노트북: `python tools/doa.py --live --ws 8081 --web 8080 --model models/yamnet.tflite`, 방화벽에서 UDP 5005·TCP 8080·8081 허용.
  SoundSense는 **한 대에서만** 켠다(두 대가 켜면 ESP32가 2초마다 양쪽을 오감).
- 메시지(명세 4장): `{"schema","crying","cry":{event_id,phase,score,theta,conf,warn,…},"sensor":{last_audio_sec,calibrated,…}}`. WebSocket은 붙자마자 현재 상태 1번 → 울음 확정(`final`)·끊김(`end`) 때.
- temi 판단 (`CrySignal`, `verification/`에서 시험):
  1. `sensor.last_audio_sec`가 없거나 2초 초과 → 마이크 소리가 안 들어옴 → 무시
  2. `crying == true` + `cry.phase`가 `final`/`track` + 처음 보는 `event_id` → 울음 이벤트 1번 (`end` 무시, 같은 울음은 한 번)
  3. 회전은 **`sensor.calibrated` + `warn` 비어 있음 + `conf ≥ 0.5`**(명세 7장 "돌릴 만함")일 때만 `turnBy(-theta)`.
     아니면 울음은 받되 돌지 않고 정면부터 살핌 → 못 찾으면 양옆 → 알람.
     (명세는 `sensor.ok`가 false면 전부 믿지 말라고 하지만, 보정은 방향에만 관계되므로 보정이 안 됐어도 소리가 들어오면 울음은 받는다)
- 신뢰도: 서버 사건 기록의 `confidence`에는 `cry.score`.
- 쓰지 않는 값: `dist`(눈금 미구현), `spl_est`·`sharpness`(항상 null), `side`, `width_deg`(경고 `wide_peak`로만).
  `track`(울음 중 방향 갱신)은 SoundSense에 아직 없고, temi가 움직이는 동안 자체 소음이 엉뚱한 방향으로 잡힐 수 있어(명세 9장) 대응 중 방향 갱신은 하지 않는다.

## 노트북 MediaPipe 서버 (우는 아이 확인)

- 지금은 `C:\Users\hamse\Temi_test_1\server\stream_server.py`를 그대로 씁니다(프로토콜은 CLAUDE.md "스트리밍 서버" 참고).
  `conda activate mediapipe_env` → `python server/stream_server.py` (0.0.0.0:8765).
- temi `local.properties`: `vision.streamUrl=ws://<노트북IP>:8765/stream` (2026-12-18: 내 노트북 `192.168.1.103`)
- ⚠ 내 노트북은 공유기 와이파이를 **공용(Public) 네트워크**로 잡고 있어 Windows 방화벽이 8765 인바운드를 막을 수 있음 → 네트워크를 개인(Private)으로 바꾸거나 관리자 권한으로 TCP 8765 허용
- temi에서 **카메라 권한**이 허용되어 있어야 합니다(장난감 구조대에 한 번 들어가면 권한 창이 뜸). 없으면 카메라 확인 없이 다가갑니다.
- 개인정보: 프레임은 노트북으로만 가고 temi·노트북 어디에도 저장하지 않습니다. 서버가 좌표를 메모리에 쌓기 때문에 temi가 확인을 끝낼 때 `{"cmd":"reset"}`을 보내 비웁니다(`save`는 보내지 않음). **`--save-on-exit` 옵션으로 실행하지 마세요.**
- 나중에 팀원 Docker 서버와 한 곳에 합칠지는 팀 결정 필요.

### 우는 모습 규칙 (`vision/CryingCues.java`)

학습 모델이 아니라 규칙입니다. 소리로 이미 울음을 들었기 때문에 "그 방향의 누가 우는 아이인지" 고르는 용도입니다.

| 단서 | 조건 | 점수 |
| --- | --- | --- |
| 우는 얼굴 | 입 벌림(입술 사이/입 너비) ≥ 0.35 **그리고** 눈 뜸(눈 위아래/눈 너비) ≤ 0.18 | 0.6 |
| (입만 크게) | 입 벌림 ≥ 0.45 | 0.25 |
| (눈만 찡그림) | 눈 뜸 ≤ 0.18 | 0.15 |
| 손을 얼굴로 | 손목·검지가 코·눈에서 어깨 너비 × 0.7 이내 (한 손 0.45, 두 손 0.5) | 0.45~0.5 |
| 고개 숙임 | (어깨선 y − 코 y) / 어깨 너비 < 0.25 | 0.3 |

점수 0.5 이상이면 그 프레임은 "우는 모습". 아이가 멀면 얼굴 좌표가 안 나오기 쉬워 자세 단서가 주로 쓰입니다.
Holistic은 **한 사람만** 잡습니다. 여러 아이가 보이면 가장 잘 보이는 한 명만 판별됩니다.

## 설정 (`local.properties`, 바꾸면 다시 빌드)

```properties
cry.serverUrl=ws://<팀원 노트북 IP>:8081/ws/cry  # SoundSense (또는 http://<팀원 노트북 IP>:8080 폴링). 비우면 울음을 받지 않음
vision.streamUrl=ws://<노트북IP>:8765/stream     # MediaPipe 서버. 비우면 카메라 확인 없이 다가감
agent.ruleEngineApiKey=<rule_engine 역할 키>      # 서버 /events 기록. 비우면 기록 안 보냄
```

연결 상태는 메인화면 오른쪽 위 상태 글자를 길게 눌러 여는 "서버 연결 테스트" 화면 맨 아래에 표시됩니다.
서버(EC2)에는 `cry` 종류 이름을 추가했으므로 **서버도 다시 배포**해야 보고서에 "울음"으로 나옵니다(배포 전에는 `cry` 그대로 표시, 기록은 정상 저장).

## 에뮬레이터에서 해 보기

개발 패널의 **"울음소리 감지"**를 누를 때마다 방향이 바뀝니다: 왼쪽 90° → 오른쪽 90° → 뒤 180° → 앞 0°.
에뮬레이터에는 노트북 서버가 없으므로 회전 → (카메라 없음) 다가가기 → 안부 → 알람 순서로 진행됩니다.
"다가가기 놓침"은 알람 화면이 위에 떠 있어 누를 수 없습니다(알람 화면에는 개발 패널이 없음).

## temi 실기기에서 확인·조정할 것 (`CryResponseSession` 상수)

| 항목 | 지금 값 | 확인할 것 |
| --- | --- | --- |
| 카메라 좌우 | `IMAGE_MIRRORED = false` | 아이가 temi 왼쪽에 있을 때 temi가 왼쪽으로 맞추는지. 반대로 돌면 true로 |
| 카메라 화각 | `CAMERA_HFOV_DEG = 60` | 맞추기 회전이 모자라거나 넘치면 조정 |
| 살펴볼 때 고개 | `LOOK_TILT_DEG = -5` | 앉아서 우는 아이가 화면에 들어오는지 |
| 회전 기준 | `-theta` | 실제로 소리 난 쪽으로 도는지 (SoundSense `--orient` 방향 부호 보정 후) |
| 카메라 충돌 | 다가가기 전에 앱 카메라를 닫음 | temi 사람 감지(beWithMe)와 앱 카메라가 동시에 못 쓰는지, 닫은 뒤 바로 감지되는지 |
| 다가가기 | approachPerson (배식과 같음) | **실기기 미확인 기능.** 감지 모드가 꺼져 있으면 도착 판정이 안 와서 30초 뒤 멈추고 그 자리에서 안부 |
| 알람 음량 | `STREAM_ALARM` 최대, 시스템 음량은 안 바꿈 | temi 음량 설정에 따라 작을 수 있음 |
| 판별 임계값 | 위 표 | 실제 아이·인형으로 점수 확인 (`adb logcat -s CryResponse`) |
| 다른 카메라 화면 | 장난감 구조대가 카메라를 쓰는 중이면 | 알람 화면이 뜨면서 그 화면이 멈춰 카메라를 놓는지 (못 열면 카메라 없이 다가감) |

로그: `adb logcat -s Emergency CryResponse CryAudioLink LandmarkStream AlarmSound EventReporter SafetyEvent`
(로그에는 좌표·영상·음성 원문을 남기지 않습니다. 판별 근거 단어와 점수만.)
