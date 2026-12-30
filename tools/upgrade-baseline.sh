#!/usr/bin/env bash
# Build the pinned Room 12 APK and the current application with the same
# ephemeral debug key. No binary or signing material leaves this runner.
set -euo pipefail
[[ "${RUNNER_ENVIRONMENT:-}" == github-hosted && "${GITHUB_ACTIONS:-}" == true ]]
: "${RUNNER_TEMP:?}"
baseline=2bf53cfdd556821d914892f80eb4c1bbc9fdd2b7
target=$(mktemp -d "$RUNNER_TEMP/upgrade-source-XXXXXX")
trap 'rm -rf -- "$target"' EXIT
git merge-base --is-ancestor "$baseline" HEAD
git archive "$baseline" app gradle.properties settings.gradle | tar -xf - -C "$target"
./gradlew --no-daemon -p "$target" :app:assembleDebug
prior="$target/app/build/outputs/apk/debug/app-debug.apk"
current=app/build/outputs/apk/debug/app-debug.apk
tools="$ANDROID_HOME/build-tools/35.0.0"
certificate() {
    "$tools/apksigner" verify --print-certs "$1" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p'
}
old=$(certificate "$prior")
[[ -n "$old" && "$old" == "$(certificate "$current")" ]]
"$tools/aapt" dump badging "$prior" > "$target/manifest.txt"
grep -q "^package: name='io.finstock.pilot' versionCode='18' versionName='0.13.1-m13'" "$target/manifest.txt"
cp "$prior" "$RUNNER_TEMP/finstock-room12.apk"
