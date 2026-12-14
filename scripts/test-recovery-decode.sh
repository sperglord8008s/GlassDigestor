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
  app/src/main/java/org/diemobile/RecoveryDecodeEngine.java tests/RecoveryDecodeTest.java tests/RecoveryRemuxTest.java
java --add-opens java.base/java.io=ALL-UNNAMED -Djava.library.path="$library" \
  -cp "$tmp:$json_test_jar" org.diemobile.RecoveryDecodeTest "$tmp"

for kind in regular fragmented; do
  if [[ $kind == regular ]]; then flags=+faststart; else flags=+empty_moov+frag_keyframe+default_base_moof; fi
  ffmpeg -v error -f lavfi -i 'testsrc2=s=96x64:r=8:d=3' -f lavfi -i 'sine=f=440:r=48000:d=3' \
    -c:v libx264 -g 8 -bf 2 -c:a aac -movflags "$flags" "$tmp/$kind.mp4"
done
java --add-opens java.base/java.io=ALL-UNNAMED -Djava.library.path="$library" \
  -cp "$tmp:$json_test_jar" org.diemobile.RecoveryRemuxTest "$tmp"
python3 - "$tmp" <<'PYTEST'
import json, pathlib, subprocess, sys

root = pathlib.Path(sys.argv[1])

def packets(path, stream):
    return json.loads(subprocess.check_output([
        'ffprobe', '-v', 'error', '-select_streams', stream, '-show_packets', '-show_data_hash', 'sha256',
        '-show_entries', 'packet=data_hash,pts_time,dts_time', '-of', 'json', str(path)
    ]))['packets']

def frames(path):
    decoded = subprocess.check_output([
        'ffmpeg', '-v', 'error', '-xerror', '-i', str(path), '-map', '0:v:0', '-f', 'framemd5', '-'
    ], text=True)
    return [line for line in decoded.splitlines() if not line.startswith('#')]

for kind in ('regular', 'fragmented'):
    original, rebuilt = root / f'{kind}.mp4', root / f'{kind}-rebuilt.mp4'
    for stream in ('v:0', 'a:0'):
        before, after = packets(original, stream), packets(rebuilt, stream)
        assert before == after, (kind, stream, len(before), len(after), before[:2], after[:2])
    assert frames(original) == frames(rebuilt) and len(frames(rebuilt)) == 24, kind

original, partial = root / 'regular.mp4', root / 'partial.mp4'
before, after = packets(original, 'v:0'), packets(partial, 'v:0')
assert 0 < len(after) < len(before) and after == before[:len(after)], (len(before), len(after))
assert 0 < len(frames(partial)) < 24
print('MP4 rebuild preserved video/audio packet bytes and timestamps. A truncated range produced a strictly decodable video prefix.')
PYTEST
