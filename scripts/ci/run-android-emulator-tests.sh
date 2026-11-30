#!/usr/bin/env bash
# AI assistance: OpenAI Codex. Bound the complete emulator test command, retaining failures.
set -euo pipefail

readonly DIAGNOSTICS_DIR="app/build/reports/ci-android"
readonly SCREENSHOTS_DIR="app/build/outputs/device-screenshots"
readonly FIREBASE_TOOLS_VERSION="${FIREBASE_TOOLS_VERSION:-15.32.1}"
mkdir -p "${DIAGNOSTICS_DIR}"

# Retain the full device log, and show the current test in the live Actions log.
adb logcat -c
adb logcat -v threadtime > "${DIAGNOSTICS_DIR}/logcat.txt" 2>&1 &
readonly LOGCAT_PID=$!
adb logcat -v brief TestRunner:I '*:S' &
readonly PROGRESS_PID=$!

collect_diagnostics() {
  local status=$?
  trap - EXIT
  set +e
  if ((status != 0)); then
    timeout 10s adb shell dumpsys activity > "${DIAGNOSTICS_DIR}/activity.txt" 2>&1
    timeout 10s adb shell ps -A > "${DIAGNOSTICS_DIR}/processes.txt" 2>&1
    timeout 10s adb exec-out screencap -p > "${DIAGNOSTICS_DIR}/screen.png" 2>/dev/null
    timeout 10s adb pull /sdcard/Android/data/com.android.sample/files "${SCREENSHOTS_DIR}"
  fi
  local log
  for log in firebase-debug.log firestore-debug.log; do
    if [[ -f "${log}" ]]; then cp "${log}" "${DIAGNOSTICS_DIR}/"; fi
  done
  kill "${LOGCAT_PID}" "${PROGRESS_PID}" 2>/dev/null
  wait "${LOGCAT_PID}" "${PROGRESS_PID}" 2>/dev/null
  exit "${status}"
}
trap collect_diagnostics EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

# The command timeout also covers Firebase startup. The runner timeout identifies a stuck test;
# the command/step/job limits still protect against a blocked UI thread or teardown.
timeout --signal=TERM --kill-after=30s 15m \
  npx --yes "firebase-tools@${FIREBASE_TOOLS_VERSION}" emulators:exec \
  --non-interactive --project demo-commando --config firebase.json --only auth,firestore \
  './gradlew connectedCheck --parallel --build-cache --info --stacktrace -Pandroid.testInstrumentationRunnerArguments.firebaseEmulatorHost=10.0.2.2 -Pandroid.testInstrumentationRunnerArguments.timeout_msec=180000 -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true'

adb pull /sdcard/Android/data/com.android.sample/files "${SCREENSHOTS_DIR}"
