#!/usr/bin/env bash
# Disposable GitHub-hosted VM only. No account. Only a new empty lab folder can be selected in the system picker.
set -euo pipefail
[[ "$RUNNER_ENVIRONMENT" == github-hosted && "$(id -un)" == runner ]]
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/build-tools/35.0.0:$PATH"
api=34
export ANDROID_USER_HOME="$RUNNER_TEMP/finstock-android-$api"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"
image="system-images;android-$api;google_apis;x86_64"
sdkmanager --install 'emulator' "$image" > "$RUNNER_TEMP/sdk.log"
echo no | avdmanager create avd --name finstock --package "$image" --device pixel_5 --path "$ANDROID_AVD_HOME/finstock.avd"
test -s "$ANDROID_AVD_HOME/finstock.avd/config.ini"
# Keep the registration beside the explicit AVD path across SDK layout changes.
printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-%s\n' "$ANDROID_AVD_HOME/finstock.avd" "$api" > "$ANDROID_AVD_HOME/finstock.ini"
emulator -list-avds | grep -Fx finstock
args=("$ANDROID_HOME/emulator/emulator" -avd finstock -no-window -no-snapshot -no-boot-anim -no-audio -gpu swiftshader_indirect -accel on -cores 2 -memory 3072)
# GitHub-hosted disposable VM only. Limit access to the runner's primary group.
# https://github.blog/changelog/2024-04-02-github-actions-hardware-accelerated-android-virtualization-now-available/
[[ -c /dev/kvm && "$(id -un)" == runner ]]
previous_group=$(stat -c %g /dev/kvm)
cleanup() {
    tail -20 "$RUNNER_TEMP/avd.log" || true
    adb emu kill || true
    for _ in {1..20}; do
        kill -0 "$pid" 2>/dev/null || break
        sleep 1
    done
    avdmanager delete avd --name finstock || true
    if [[ "$previous_group" != "$(stat -c %g /dev/kvm)" ]]; then
        sudo -n chgrp "$previous_group" /dev/kvm
    fi
}
trap cleanup EXIT
if [[ ! -w /dev/kvm ]]; then
    sudo -n chgrp "$(id -gn)" /dev/kvm
fi
[[ -w /dev/kvm ]]
adb start-server
"${args[@]}" > "$RUNNER_TEMP/avd.log" 2>&1 &
pid=$!
for i in {1..120}; do
    kill -0 "$pid"
    if [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then break; fi
    sleep 2
done
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
adb shell wm dismiss-keyguard
sleep 8
adb shell input keyevent 82
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
adb shell settings put global animator_duration_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global window_animation_scale 0
sleep 3
[[ "$(adb shell settings get global airplane_mode_on | tr -d '\r')" == 1 ]]
if adb shell 'ip route; ip -6 route' | grep -q '^default'; then echo 'Network is still connected'; exit 1; fi
abis=$(adb shell getprop ro.product.cpu.abilist)
echo "Offline test ABI $abis"
case "$PROJECT" in
  inventra) pkg=com.inventra.app ;;
  mmex) pkg=com.money.manager.ex ;;
  myexpenses) pkg=org.totschnig.myexpenses.debug ;;
  *) exit 2 ;;
esac
apk="$RUNNER_TEMP/test.apk"
aapt dump badging "$apk" > "$RUNNER_TEMP/badging"
grep -F "package: name='$pkg'" "$RUNNER_TEMP/badging"
adb install "$apk"
mkdir -p reference
python3 docs/M00/trials/device/trial.py
