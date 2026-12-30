#!/usr/bin/env bash
# Standalone experiment, not an application dependency.
set -euo pipefail
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/build-tools/35.0.0:$PATH"
dir="$(mktemp -d)"
remote="/data/local/tmp/finstock-eval-$$.jar"
cleanup() {
  rm -rf "$dir"
  if [[ "${on_device:-no}" == yes ]]; then adb shell rm -f "$remote"; fi
}
trap cleanup EXIT
if [[ -n "${EVALEX_JAR:-}" ]]; then
    cp "$EVALEX_JAR" "$dir/eval.jar"
else
    curl -fsS --max-time 40 https://repo.maven.apache.org/maven2/com/ezylang/EvalEx/3.8.0/EvalEx-3.8.0.jar -o "$dir/eval.jar"
fi
echo "fda86f48ec5cf3d42e003a5adfbcd8e1bab2f8e3fb1a337f5879eb26dbc91bd6  $dir/eval.jar" | sha256sum -c -
javac --release 17 -cp "$dir/eval.jar" -d "$dir" "$(dirname "$0")/FormulaProbe.java"
java -cp "$dir:$dir/eval.jar" FormulaProbe
d8 --min-api 34 --lib "$ANDROID_HOME/platforms/android-35/android.jar" --output "$dir/probe.jar" "$dir/eval.jar" "$dir/FormulaProbe.class"
wc -c "$dir/eval.jar" "$dir/probe.jar"
if [[ "${1:-}" == device ]]; then
    [[ "$RUNNER_ENVIRONMENT" == github-hosted && "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
    on_device=yes
    adb push "$dir/probe.jar" "$remote"
    adb shell "chmod 444 $remote && CLASSPATH=$remote app_process /data/local/tmp FormulaProbe"
fi
