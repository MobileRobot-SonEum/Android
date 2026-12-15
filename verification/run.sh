#!/usr/bin/env bash
# 로봇·Android 없이 게임/명령/배식/AI 모드 단계 표시/울음 대응 로직을 JVM에서 시험한다 (android.* 는 stubs/의 흉내).
# 실행: bash verification/run.sh   (javac·java는 Android Studio JBR 사용)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
SRC="$ROOT/../app/src/main/java"
PKG="$SRC/com/damum/daycaretemi"
mkdir -p "$ROOT/classes"
javac -encoding UTF-8 -d "$ROOT/classes" \
  "$ROOT"/stubs/android/os/*.java "$ROOT"/stubs/android/util/*.java "$ROOT"/stubs/androidx/annotation/*.java \
  "$PKG"/robot/RobotController.java \
  "$PKG"/safety/SafetyEvent.java \
  "$PKG"/safety/SafetyEventBus.java   "$PKG"/safety/CryResponseSession.java   "$PKG"/safety/CrySignal.java   "$PKG"/vision/CryingCues.java \
  "$PKG"/game/HideAndSeekGame.java \
  "$PKG"/server/CommandRunner.java \
  "$PKG"/play/MemoryGame.java \
  "$PKG"/play/OfflineMemoryPlanner.java \
  "$PKG"/play/PlaySupportCoach.java \
  "$PKG"/meal/ServingSession.java \
  "$PKG"/meal/TableServingSession.java \
  "$PKG"/ai/TeacherStep.java \
  "$PKG"/ai/TeacherSteps.java \
  "$PKG"/cleanup/CleanupGameEngine.java \
  "$PKG"/cleanup/FloorAnomalyAnalyzer.java \
  "$PKG"/cleanup/CleanupAreaConfig.java \
  "$ROOT"/test/CleanupGameScenarios.java \
  "$ROOT"/test/TestScenarios.java \
  "$ROOT"/test/CommandRunnerScenarios.java \
  "$ROOT"/test/LiteGameScenarios.java \
  "$ROOT"/test/ServingScenarios.java \
  "$ROOT"/test/AiModeScenarios.java \
  "$ROOT"/test/TableServingScenarios.java   "$ROOT"/test/CryResponseScenarios.java
java -cp "$ROOT/classes" TestScenarios
java -cp "$ROOT/classes" CommandRunnerScenarios
java -cp "$ROOT/classes" LiteGameScenarios
java -cp "$ROOT/classes" ServingScenarios
java -cp "$ROOT/classes" AiModeScenarios
java -cp "$ROOT/classes" TableServingScenarios
java -cp "$ROOT/classes" CleanupGameScenarios
java -cp "$ROOT/classes" CryResponseScenarios
