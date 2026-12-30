#!/usr/bin/env bash
# Last Android 36 instrumentation, after the normal app and transfer verification.
set -euo pipefail
[[ "${RUNNER_ENVIRONMENT:-}" == github-hosted && "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
dir=$(mktemp -d)
trap 'rm -rf "$dir"' EXIT
curl -fsS --max-time 60 --retry 2 https://repo.maven.apache.org/maven2/com/patrykandpatrick/vico/core/2.0.0/core-2.0.0.aar -o "$dir/core-2.0.0.aar"
./gradlew --no-daemon -PchartProbe="$dir/core-2.0.0.aar" :app:assembleDebugAndroidTest
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
result=$(adb shell am instrument -w io.finstock.pilot.test/io.finstock.pilot.ChartInstrumentation)
if ! grep -Eq 'chart=canvas_us=[0-9]+,vico_us=[0-9]+' <<<"$result"; then
    adb logcat -d -s ChartTrial:E | tail -30
    exit 1
fi
echo "PASS Android chart year, 12 months and missing cost"
grep 'chart=canvas_us=' <<<"$result"
