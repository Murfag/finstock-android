#!/usr/bin/env bash
# Resolve the test images once, before running tests in offline SDK mode.
set -eu
dest="${RUNNER_TEMP:?}/robo-sdk"
mkdir -p "$dest"
while read -r sha name; do
    version="${name#android-all-instrumented-}"
    version="${version%.jar}"
    path="org/robolectric/android-all-instrumented/$version/$name"
    local_path="$dest/$name"
    if [[ "$name" == nativeruntime-dist-compat-* ]]; then
        path="org/robolectric/nativeruntime-dist-compat/1.0.16/$name"
        local_path="$dest/repo/$path"
        mkdir -p "$(dirname "$local_path")"
    fi
    for origin in https://maven-central.storage-download.googleapis.com/maven2 https://repo.maven.apache.org/maven2; do
        if curl -fsS --retry 2 --retry-delay 3 --max-time 95 "$origin/$path" -o "$local_path" &&
           echo "$sha  $local_path" | sha256sum -c -; then break; fi
    done
    echo "$sha  $local_path" | sha256sum -c -
done < tools/robolectric.sha256
