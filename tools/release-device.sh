#!/usr/bin/env bash
# Run only on a fresh CI VM. No owner key, owner database or published APK.
set -euo pipefail
[[ "${RUNNER_ENVIRONMENT:-}" == github-hosted && "${GITHUB_ACTIONS:-}" == true ]]
: "${RUNNER_TEMP:?}"
baseline=2bf53cfdd556821d914892f80eb4c1bbc9fdd2b7
git merge-base --is-ancestor "$baseline" HEAD
umask 077
area=$(mktemp -d "$RUNNER_TEMP/finstock-release-test-XXXXXX")
trap 'rm -rf -- "$area"' EXIT
mkdir "$area/source"
git archive "$baseline" app gradle.properties settings.gradle | tar -xf - -C "$area/source"
./gradlew --no-daemon -p "$area/source" :app:assembleRelease
old="$area/source/app/build/outputs/apk/release/app-release-unsigned.apk"
current=app/build/outputs/apk/release/app-release-unsigned.apk
export PATH="$ANDROID_HOME/build-tools/35.0.0:$PATH"
aapt dump badging "$old" > "$area/manifest.txt"
grep -q "^package: name='io.finstock.pilot' versionCode='18' versionName='0.13.1-m13'" "$area/manifest.txt"
if grep -q '^application-debuggable' "$area/manifest.txt"; then exit 1; fi

# A per-run identity is sufficient to check Android package replacement. Its
# private material is removed before the emulator is started, even on failure.
key="$area/check.p12"
export TRIAL_PASS
TRIAL_PASS=$(python3 -c 'import secrets; print(secrets.token_hex(32))')
keytool -genkeypair -alias ephemeral -keystore "$key" -storetype PKCS12 \
  -keyalg RSA -keysize 3072 -validity 2 -dname "CN=FinStock Disposable CI" \
  -storepass:env TRIAL_PASS -keypass:env TRIAL_PASS -noprompt
sign_trial() {
  apksigner sign --ks "$key" --ks-key-alias ephemeral --ks-pass env:TRIAL_PASS \
    --key-pass env:TRIAL_PASS --v4-signing-enabled false --out "$2" "$1"
}
sign_trial "$old" "$area/finstock-room12.apk"
sign_trial "$current" "$area/candidate.apk"
unset TRIAL_PASS
rm -f -- "$key"
python3 tools/check_release.py --revision "$GITHUB_SHA" "$area/candidate.apk"
python3 tools/verify_update.py "$area/candidate.apk" --previous "$area/finstock-room12.apk"
# The device harness refuses to install on a populated target.
FINSTOCK_RELEASE_TEST="$area" FINSTOCK_UPGRADE=1 bash tools/ci-device.sh 34
echo 'PASS API 34: release-to-release upgrade, temporary signing identity, no key retained'
