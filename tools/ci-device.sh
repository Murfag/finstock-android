#!/usr/bin/env bash
# One empty profile, only on the GitHub-hosted Linux runner.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_ENVIRONMENT:-}" == github-hosted ]]
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
image='system-images;android-34;google_apis;x86_64'
sdkmanager --install 'emulator' "$image" > "$RUNNER_TEMP/sdk.log"
echo no | avdmanager create avd --name finstock --package "$image" --device pixel_5
args=("$ANDROID_HOME/emulator/emulator" -avd finstock -no-window -no-snapshot -no-boot-anim -no-audio -gpu swiftshader_indirect -accel on -cores 2 -memory 3072)
if [[ ! -w /dev/kvm ]]; then
    # Use the existing device group only for this process. No udev/permission changes.
    [[ "$(stat -c %G /dev/kvm)" == kvm ]]
    args=(sudo -n -u "$(id -un)" -g kvm -- env HOME="$HOME" ANDROID_HOME="$ANDROID_HOME" "${args[@]}")
fi
adb start-server
"${args[@]}" > "$RUNNER_TEMP/avd.log" 2>&1 &
pid=$!
trap 'tail -20 "$RUNNER_TEMP/avd.log"; adb emu kill || true' EXIT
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
