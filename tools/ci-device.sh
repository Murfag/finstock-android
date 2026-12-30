#!/usr/bin/env bash
# One empty profile, only on the GitHub-hosted Linux runner.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_ENVIRONMENT:-}" == github-hosted ]]
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
image='system-images;android-34;google_apis;x86_64'
sdkmanager --install 'emulator' "$image" > "$RUNNER_TEMP/sdk.log"
echo no | avdmanager create avd --name finstock --package "$image" --device pixel_5
args=("$ANDROID_HOME/emulator/emulator" -avd finstock -no-window -no-snapshot -no-boot-anim -no-audio -gpu swiftshader_indirect -accel on -cores 2 -memory 3072)
# GitHub-hosted disposable VM only. Limit access to the runner's primary group.
# https://github.blog/changelog/2024-04-02-github-actions-hardware-accelerated-android-virtualization-now-available/
[[ -c /dev/kvm && "$(id -un)" == runner ]]
previous_group=$(stat -c %g /dev/kvm)
cleanup() {
    tail -20 "$RUNNER_TEMP/avd.log" || true
    adb emu kill || true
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
    if [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then
        adb shell input keyevent 82
        python3 tools/device-ui.py
        tools/android-smoke.sh accounting
        exit 0
    fi
    sleep 2
done
echo 'API 34 failed to boot'
exit 1
