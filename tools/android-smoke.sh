#!/usr/bin/env bash
# Run only against a disposable emulator with synthetic data.
set -euo pipefail
: "${ANDROID_HOME:?Set ANDROID_HOME}"
adb="$ANDROID_HOME/platform-tools/adb"
test "$("$adb" shell getprop ro.kernel.qemu | tr -d '\r')" = 1 || { echo "Use an emulator"; exit 1; }
case "${1:-accounting}" in
  accounting) probe=AccountingSmoke ;;
  excel) probe=ExcelSmoke ;;
  *) echo "Use accounting or excel"; exit 2 ;;
esac
scratch=$(mktemp -d)
device=/data/local/tmp/finstock-probe-$$
"$adb" shell mkdir "$device"
trap '"$adb" shell rm -f "$device/probe.apk" "$device/runner.jar"; "$adb" shell rmdir "$device"; rm -rf "$scratch"' EXIT
javac --release 17 -cp "$ANDROID_HOME/platforms/android-35/android.jar" -d "$scratch" "tools/$probe.java"
"$ANDROID_HOME/build-tools/35.0.0/d8" --min-api 34 --lib "$ANDROID_HOME/platforms/android-35/android.jar" --output "$scratch/runner.jar" "$scratch/$probe.class"
"$adb" push "$scratch/runner.jar" "$device/runner.jar"
"$adb" push app/build/outputs/apk/debug/app-debug.apk "$device/probe.apk"
"$adb" shell "chmod 444 $device/runner.jar $device/probe.apk && CLASSPATH=$device/runner.jar:$device/probe.apk app_process $device $probe"
