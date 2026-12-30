#!/usr/bin/env bash
# One empty profile, only on the GitHub-hosted Linux runner.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true && "${RUNNER_ENVIRONMENT:-}" == github-hosted ]]
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
api=${1:-34}
[[ "$api" == 34 || "$api" == 36 ]]
# Exit 75 is reserved by device-ui.py for an ANR of the pre-install
# launcher on an empty profile. Run in a child so EXIT tears down that VM
# before provisioning another. All application failures are terminal.
if [[ "$api" == 34 && -z "${2:-}" ]]; then
    result=0
    marker=$(mktemp -d "$RUNNER_TEMP/launcher-XXXXXXXX")/anr
    FINSTOCK_COLD_LAUNCHER_MARKER="$marker" bash "$0" 34 initial || result=$?
    if [[ "$result" != 75 || ! -f "$marker" ]]; then exit "$result"; fi
    echo "::warning::Launcher ANR before APK installation. Replacing the disposable AVD once."
    exec bash "$0" 34 replacement
fi
export ANDROID_USER_HOME="$RUNNER_TEMP/finstock-android-$api-${2:-initial}"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"
image="system-images;android-$api;google_apis;x86_64"
# Retry only SDK archive/download failures before provisioning an AVD.
# Test failures, unsupported packages and licence errors must remain visible.
for attempt in 1 2 3; do
    log="$RUNNER_TEMP/sdk-$api-$attempt.log"
    if sdkmanager --install 'emulator' "$image" > "$log" 2>&1; then
        break
    fi
    tail -c 700 "$log" >&2
    if [[ "$attempt" == 3 ]] || ! grep -Eiq 'Error reading Zip content|Unexpected end of (file|stream)|Read timed out|Connection reset' "$log"; then
        exit 1
    fi
    echo "Retrying SDK download for API $api" >&2
    sleep $((attempt * 5))
done
echo no | avdmanager create avd --name finstock --package "$image" --device pixel_5 --path "$ANDROID_AVD_HOME/finstock.avd"
test -s "$ANDROID_AVD_HOME/finstock.avd/config.ini"
# Keep the registration beside the explicit AVD path across SDK layout changes.
printf 'avd.ini.encoding=UTF-8\npath=%s\ntarget=android-%s\n' "$ANDROID_AVD_HOME/finstock.avd" "$api" > "$ANDROID_AVD_HOME/finstock.ini"
emulator -list-avds | grep -Fx finstock
# Leave memory available for the host, including Gradle during instrumented tests.
cores=$(nproc)
if (( cores > 4 )); then cores=4; fi
ram=3072
if (( $(awk '/^MemTotal:/ { print $2 }' /proc/meminfo) >= 12582912 )); then ram=4096; fi
echo "Disposable AVD: $cores vCPUs, $ram MiB"
args=("$ANDROID_HOME/emulator/emulator" -avd finstock -no-window -no-snapshot -no-boot-anim -no-audio -gpu swiftshader_indirect -accel on -cores "$cores" -memory "$ram")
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
# Match Android Tradefed's foreground user-state probe. Some images do not
# implement "cmd user is-user-unlocked". Unknown states never count as ready.
boot_ready() {
    [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]] || return 1
    [[ "$(adb shell getprop init.svc.bootanim 2>/dev/null | tr -d '\r')" != running ]] || return 1
    adb shell am get-started-user-state 0 2>/dev/null | grep -w RUNNING_UNLOCKED >/dev/null ||
        adb shell dumpsys activity users 2>/dev/null | grep -E 'User #0:.*state=RUNNING_UNLOCKED' >/dev/null
}
ready_since=-1
for i in {1..120}; do
    kill -0 "$pid"
    if ! boot_ready; then
        if (( ready_since >= 0 )); then echo "API $api: readiness interrupted"; fi
        ready_since=-1
    elif (( ready_since < 0 )); then
        adb shell settings put system screen_off_timeout 1800000
        ready_since=$SECONDS
        echo "API $api: waiting for first-boot services"
    elif (( SECONDS - ready_since >= 20 )); then
        echo "API $api: user unlocked and boot stable for 20s"
        if [[ -n "${FINSTOCK_RELEASE_TEST:-}" ]]; then
            [[ "$api" == 34 && "${FINSTOCK_UPGRADE:-}" == 1 ]]
            python3 tools/device-ui.py
            exit 0
        fi
        if [[ "$api" == 34 ]]; then
            python3 tools/device-ui.py
            tools/android-smoke.sh accounting
        fi
        if [[ "$api" == 36 ]]; then adb shell input keyevent 82; fi
        python3 tools/transfer-device.py
        if [[ "$api" == 34 ]]; then bash docs/M07/trial/run.sh device; fi
        if [[ "$api" == 36 ]]; then
            bash tools/chart-check.sh
            env -u ANDROID_USER_HOME ./gradlew --no-daemon -PexcelProbe :app:testDebugUnitTest :app:assembleDebug
            tools/android-smoke.sh excel
            tools/legacy-smoke.sh
        fi
        exit 0
    fi
    sleep 2
done
echo "API $api failed to boot"
exit 1
