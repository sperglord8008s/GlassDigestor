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

# Missing moov, real AAC chunks, IDR anchors, multislice pictures and different decode/display orders.
for kind in interleaved fractional no-b; do
  rate=8
  bframes=2
  if [[ $kind == fractional ]]; then rate=30000/1001; fi
  if [[ $kind == no-b ]]; then bframes=0; fi
  options=(-c:v libx264 -g 12 -bf "$bframes" -x264-params "slices=2:b-adapt=0")
  ffmpeg -v error -f lavfi -i "testsrc2=s=128x96:r=$rate:d=3" -f lavfi -i 'sine=f=550:r=48000:d=3' \
    "${options[@]}" -c:a aac "$tmp/$kind.mp4"
  ffmpeg -v error -f lavfi -i "color=blue:s=128x96:r=$rate:d=1" "${options[@]}" "$tmp/$kind-ref.mp4"
done
python3 - "$tmp" <<'PYAVC'
import pathlib, struct, sys
root = pathlib.Path(sys.argv[1])
for kind in ("interleaved", "fractional", "no-b"):
    original = (root / f"{kind}.mp4").read_bytes()
    at = 0
    while at < len(original):
        size, tag = struct.unpack_from(">I4s", original, at)
        assert 8 <= size <= len(original) - at
        if tag == b"mdat":
            assert original[at + size + 4:at + size + 8] == b"moov"
            (root / f"{kind}.bin").write_bytes(b"wrapper" + original[:at + size])
            break
        at += size
    else:
        raise AssertionError("Missing media data")
PYAVC
sha256sum "$tmp/"{interleaved,fractional,no-b}{.bin,-ref.mp4} > "$tmp/input.sha256"
javac --release 11 -cp "$tmp:$json_test_jar" -d "$tmp" \
  app/src/main/java/org/diemobile/recovery/*.java \
  app/src/main/java/org/diemobile/{Inspector,FileRange,RangeAnalysis,EvidenceRows,PreparedExport,RecoveryProbe,RecoveryAvcExport}.java \
  tests/RecoveryTimedAvcTest.java
java --add-opens java.base/java.io=ALL-UNNAMED -Djava.library.path="$library" \
  -cp "$tmp:$json_test_jar" org.diemobile.RecoveryTimedAvcTest "$tmp"
sha256sum -c "$tmp/input.sha256"
python3 - "$tmp" <<'PYORDER'
import json, pathlib, subprocess, sys
from fractions import Fraction

root = pathlib.Path(sys.argv[1])

def frames(name):
    file = str(root / f"{name}.mp4")
    stream = json.loads(subprocess.check_output([
        "ffprobe", "-v", "error", "-select_streams", "v:0", "-show_streams", "-show_frames",
        "-show_entries", "stream=time_base:frame=pts", "-of", "json", file
    ]))
    timebase = Fraction(stream["streams"][0]["time_base"])
    times = [frame["pts"] * timebase for frame in stream["frames"]]
    decoded = subprocess.check_output([
        "ffmpeg", "-v", "error", "-xerror", "-i", file, "-map", "0:v:0", "-vsync", "0", "-f", "framemd5", "-"
    ], text=True)
    hashes = [line.split(",")[-1].strip() for line in decoded.splitlines() if not line.startswith("#")]
    assert len(times) == len(hashes)
    return times, hashes

for name in ("interleaved", "fractional", "no-b"):
    original = frames(name)
    recovered = frames(name + "-timed")
    assert len(original[0]) == (90 if name == "fractional" else 24)
    assert original == recovered, (name, original[0][:5], recovered[0][:5])
    print(f"{name}: all {len(original[0])} decoded picture hashes and presentation times match")
manual = frames("manual")
assert manual[0] == [Fraction(i, 12) for i in range(24)] and manual[1] == frames("interleaved")[1]
print("12 fps manual override preserves picture order and every decoded hash")
PYORDER

ffmpeg -v error -f lavfi -i 'testsrc2=s=64x48:r=8:d=0.25' -c:v libx264 -bf 0 "$tmp/batch-original.mp4"
ffmpeg -v error -f lavfi -i 'color=green:s=64x48:r=8:d=0.25' -c:v libx264 -bf 0 "$tmp/batch-ref.mp4"
javac --release 11 -cp "$tmp:$json_test_jar" -d "$tmp" \
  app/src/main/java/org/diemobile/{InputSnapshot,RecoveryBatch,RecoveryFragmentTrials,RecoveryCarveExport}.java \
  tests/RecoveryBatchTest.java
java -Xmx192m --add-opens java.base/java.io=ALL-UNNAMED -Djava.library.path="$library" \
  -cp "$tmp:$json_test_jar" org.diemobile.RecoveryBatchTest "$tmp"
for clip in "$tmp/batch-original.mp4" "$tmp"/batch-results/49-*-search-estimated-*.mp4; do
  ffmpeg -v error -xerror -i "$clip" -map 0:v:0 -f framemd5 - | grep '^0,' > "$clip.hashes"
done
cmp "$tmp/batch-original.mp4.hashes" "$tmp"/batch-results/49-*-search-estimated-*.mp4.hashes
