#!/usr/bin/env bash
set -euo pipefail
[[ "$RUNNER_ENVIRONMENT" == github-hosted && "$(id -un)" == runner ]]
case "$PROJECT" in
    inventra) version=8.11.1; sha=f397b287023acdba1e9f6fc5ea72d22dd63669d59ed4a289a29b1a76eee151c6; sdk=35 ;;
    mmex) version=9.4.0; sha=60ea723356d81263e8002fec0fcf9e2b0eee0c0850c7a3d7ab0a63f2ccc601f3; sdk=36 ;;
    myexpenses) version=9.9.4; sha=b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b; sdk=37.2 ;;
    *) exit 2 ;;
esac
export PATH="$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/build-tools/35.0.0:$RUNNER_TEMP/gradle-$version/bin:$PATH"
curl -fsSL --retry 2 "https://services.gradle.org/distributions/gradle-$version-bin.zip" -o "$RUNNER_TEMP/gradle.zip"
echo "$sha  $RUNNER_TEMP/gradle.zip" | sha256sum -c -
unzip -q "$RUNNER_TEMP/gradle.zip" -d "$RUNNER_TEMP"
sdkmanager --install "platforms;android-$sdk" > "$RUNNER_TEMP/platform.log"
export TMPDIR="$RUNNER_TEMP/src"
mkdir -p "$TMPDIR"
bash tools/trial.sh "$PROJECT"
mapfile -t apk < <(find "$TMPDIR" -path '*/build/outputs/apk/*' -name '*.apk')
[[ ${#apk[@]} == 1 ]]
apksigner verify "${apk[0]}"
cp "${apk[0]}" "$RUNNER_TEMP/test.apk"
