#!/usr/bin/env bash
set -euo pipefail
tools="$ANDROID_HOME/build-tools/35.0.0"
sdk="$ANDROID_HOME/platforms/android-35/android.jar"
src="$(cd "$(dirname "$0")" && pwd)"
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
cd "$out"
javac --release 11 -cp "$sdk" -d . "$src/WindowProbe.java"
"$tools/d8" --min-api 34 --lib "$sdk" --output . io/finstock/windowprobe/WindowProbe.class
"$tools/aapt2" link --manifest "$src/AndroidManifest.xml" -I "$sdk" -o base.apk
zip -q base.apk classes.dex
"$tools/zipalign" -f 4 base.apk aligned.apk
keytool -genkeypair -alias probe -keyalg RSA -keystore test.p12 -storepass disposable -dname CN=AVD -validity 2 >/dev/null
"$tools/apksigner" sign --ks test.p12 --ks-pass pass:disposable --out probe.apk aligned.apk
"$tools/apksigner" verify probe.apk
if [[ "${1:-}" == install ]]; then
    [[ "$RUNNER_ENVIRONMENT" == github-hosted && "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
    adb install probe.apk
fi
