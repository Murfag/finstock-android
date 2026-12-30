#!/usr/bin/env bash
# Run only in a clean, disposable Android build environment without credentials.
set -euo pipefail
case "${1:-}" in
  myexpenses) repo=mtotschnig/MyExpenses; rev=1d5debab88609e28624c01e20b0387952d391687; task=:myExpenses:assembleExternDebug; version=9.9.4 ;;
  mmex) repo=moneymanagerex/android-money-manager-ex; rev=ac797c5e96a6ebcb50426a050f590efcdcc5cd42; task=:app:assembleFdroidDebug; version=9.4.0 ;;
  inventra) repo=itswael/inventra; rev=fd0f1be3e6aac72b91b2fd29d7eee03d193e55a3; task=:app:assembleDebug; version=8.11.1 ;;
  *) echo 'Usage: trial.sh myexpenses|mmex|inventra' >&2; exit 2 ;;
esac
: "${ANDROID_HOME:?Set ANDROID_HOME}"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 17}"
dir=$(mktemp -d)
echo "Build directory: $dir"
cd "$dir"
git init -q
git remote add origin "https://github.com/$repo.git"
git fetch --depth=1 origin "$rev"
git checkout -q --detach FETCH_HEAD
test "$(git rev-parse HEAD)" = "$rev"
export CI=1
# Install the pinned Gradle externally. Inventra does not supply a wrapper JAR.
gradle --version | grep -Fx "Gradle $version"
time gradle --no-daemon --max-workers=3 --console=plain "$task"
find . -path '*/build/outputs/apk/*' -name '*.apk' -exec sha256sum {} +
