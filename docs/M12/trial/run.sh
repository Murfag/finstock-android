#!/usr/bin/env bash
set -euo pipefail
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
echo "2359f6d147b465f3c3bd0c94308bb3be5a873558c0d8193cdcd860a9c0db353b  ${VICO_CORE:?}" | sha256sum -c -
unzip -p "$VICO_CORE" classes.jar > "$tmp/core.jar"
cp="$tmp/core.jar:${KOTLIN_STDLIB:?}"
"$JAVA_HOME/bin/javac" --release 17 -cp "$cp" -d "$tmp" "$(dirname "$0")/Series.java"
"$JAVA_HOME/bin/java" -cp "$tmp:$cp" Series
