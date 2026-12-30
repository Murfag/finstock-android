#!/usr/bin/env bash
# Synthetic BIFF8 generated in this build. Never point at a personal profile.
set -euo pipefail
: "${ANDROID_HOME:?Set ANDROID_HOME}"
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
./gradlew --no-daemon -p tools/poi legacyFixture
work=tools/poi/build/legacy
javac --release 17 -cp "$work/*" -d "$work" tools/LegacySmoke.java
java -cp "$work:$work/*" LegacySmoke "$work/sample.xls"
"$ANDROID_HOME/build-tools/35.0.0/d8" --min-api 34 --lib "$ANDROID_HOME/platforms/android-35/android.jar" --output "$work/legacy.zip" "$work/LegacySmoke.class" "$work"/*.jar
device=/data/local/tmp/finstock-legacy-$$
adb shell mkdir "$device"
trap 'adb shell rm -f "$device/legacy.zip" "$device/sample.xls"; adb shell rmdir "$device"' EXIT
adb push "$work/legacy.zip" "$work/sample.xls" "$device/"
adb shell "chmod 444 $device/legacy.zip && CLASSPATH=$device/legacy.zip app_process $device LegacySmoke $device/sample.xls"
