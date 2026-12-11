#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
set -euo pipefail
cd "$(dirname "$0")/.."
source scripts/test-dependencies.sh
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
load_json_test_dependency "$tmp"
library="$PWD/app/build/host-recovery-decode"
test -f "$library/libdierecovery.so" || { echo 'Run bash scripts/build-recovery-decode.sh host first.' >&2; exit 1; }

ffmpeg -v error -f lavfi -i 'testsrc2=s=96x64:r=8:d=1' -c:v libx264 -bf 2 -f h264 "$tmp/source.h264"
ffmpeg -v error -f lavfi -i 'sine=f=440:r=48000:d=1' -c:a aac -f adts "$tmp/source.aac"
for kind in h264 aac; do
  ffprobe -v error -show_frames -show_entries frame=width,height,nb_samples,sample_rate,channels \
    -of json "$tmp/source.$kind" > "$tmp/$kind-frames.json"
done
javac --release 11 -cp "$json_test_jar" -d "$tmp" \
  app/src/main/java/org/diemobile/RecoveryDecodeEngine.java tests/RecoveryDecodeTest.java
java --add-opens java.base/java.io=ALL-UNNAMED -Djava.library.path="$library" \
  -cp "$tmp:$json_test_jar" org.diemobile.RecoveryDecodeTest "$tmp"
