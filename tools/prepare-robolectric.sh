#!/usr/bin/env bash
# Resolve the test images once, before running tests in offline SDK mode.
set -eu
dest="${RUNNER_TEMP:?}/robo-sdk"
mkdir -p "$dest"
while read -r sha name; do
    version="${name#android-all-instrumented-}"
    version="${version%.jar}"
    for origin in https://repo.maven.apache.org/maven2 https://maven-central.storage-download.googleapis.com/maven2; do
        if curl -fsS --retry 2 --retry-delay 3 --max-time 95 "$origin/org/robolectric/android-all-instrumented/$version/$name" -o "$dest/$name" &&
           echo "$sha  $dest/$name" | sha256sum -c -; then break; fi
    done
    echo "$sha  $dest/$name" | sha256sum -c -
done < tools/robolectric.sha256
