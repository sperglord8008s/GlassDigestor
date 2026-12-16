#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
javac --release 11 -d "$tmp" app/src/main/java/org/diemobile/recovery/*.java tests/RecoveryTest.java tests/FragmentRecoveryTest.java tests/AdtsRecoveryTest.java tests/AnnexBRecoveryTest.java tests/AvcPayloadRecoveryTest.java
if command -v ffmpeg >/dev/null && command -v python3 >/dev/null; then
  ffmpeg -v error -f lavfi -i 'color=blue:s=64x64:r=5:d=1' -c:v mpeg4 "$tmp/healthy.mp4"
  python3 - "$tmp/healthy.mp4" "$tmp/broken.mp4" <<'PY'
import sys, struct
b=open(sys.argv[1],'rb').read(); p=0
while p+8<=len(b):
    n,t=struct.unpack_from('>I4s',b,p)
    assert n>=8 and p+n<=len(b)
    if t==b'moov':
        open(sys.argv[2],'wb').write(b[:p]+b[p+n:]); break
    p+=n
else: raise RuntimeError('missing moov')
PY
  java -cp "$tmp" org.diemobile.recovery.RecoveryTest "$tmp/healthy.mp4" "$tmp/broken.mp4"
  for color in red green; do
    ffmpeg -v error -f lavfi -i "color=${color}:s=64x64:r=5:d=2" -c:v mpeg4 -g 5 \
      -movflags +empty_moov+frag_keyframe+default_base_moof+skip_trailer "$tmp/$color.mp4"
  done
  python3 - "$tmp" <<'PYTEST'
import pathlib, struct, sys
root = pathlib.Path(sys.argv[1])
full = (root / "green.mp4").read_bytes()
offset = 0
while full[offset + 4:offset + 8] != b"moof":
    offset += struct.unpack_from(">I", full, offset)[0]
source = full[offset:]
(root / "fragments.bin").write_bytes(source)
bad = bytearray(source)
tfhd = bad.index(b"tfhd")
bad[tfhd + 5] &= ~2  # Clear default-base-is-moof in the real fragment.
(root / "invalid.bin").write_bytes(bad)
boxes = []
start = offset
while start < len(full):
    n, kind = struct.unpack_from(">I4s", full, start)
    boxes.append((start, n, kind))
    start += n
assert [kind for _, _, kind in boxes] == [b"moof", b"mdat", b"moof", b"mdat"]
second_moof, last_mdat = boxes[2][0], boxes[3][0]
tail = bytearray(full[second_moof:])
struct.pack_into(">I", tail, last_mdat - second_moof, boxes[3][1] + 4096)
false_anchor = struct.pack(">I4sI4s", 8, b"moof", 8, b"free")
(root / "corrupt-fragments.mp4").write_bytes(full[:second_moof] + b"\xff" * 23 + false_anchor + tail + b"lost padding")
(root / "missing-sample.mp4").write_bytes(full[:-1])
PYTEST
  sha256sum "$tmp/red.mp4" "$tmp/fragments.bin" > "$tmp/source.sha256"
  java -cp "$tmp" org.diemobile.recovery.FragmentRecoveryTest "$tmp/red.mp4" \
    "$tmp/fragments.bin" "$tmp/invalid.bin" "$tmp/recovered.mp4"
  source scripts/test-dependencies.sh
  load_json_test_dependency "$tmp"
  javac --release 11 -cp "$tmp:$json_test_jar" -d "$tmp" \
    app/src/main/java/org/diemobile/{Inspector,InputSnapshot,FileRange,RangeAnalysis,EvidenceRows,PreparedExport,RecoveryProbe,RecoveryFragmentTrials,RecoveryCarveExport}.java \
    tests/FragmentTrialCheckpointTest.java tests/FragmentCarveTest.java
  java -cp "$tmp:$json_test_jar" org.diemobile.FragmentTrialCheckpointTest "$tmp/red.mp4" \
    "$tmp/fragments.bin" "$tmp" "$tmp/recovered.mp4"
  java -cp "$tmp:$json_test_jar" org.diemobile.FragmentCarveTest "$tmp"
  sha256sum -c "$tmp/source.sha256"
  for file in green recovered; do
    ffmpeg -v error -xerror -i "$tmp/$file.mp4" -map 0:v:0 -f framemd5 "$tmp/$file.frames"
  done
  test "$(grep -c '^0,' "$tmp/green.frames")" -eq 10
  cmp "$tmp/green.frames" "$tmp/recovered.frames"
  ffmpeg -v error -xerror -i "$tmp/carved.mp4" -map 0:v:0 -f framemd5 "$tmp/carved.frames"
  cmp "$tmp/green.frames" "$tmp/carved.frames"
  echo 'PASS: fragment carving repairs the truncated mdat header and recovers all 10 original frames across a corrupted gap'
  echo 'PASS: all 10 fragment trial frame hashes and timestamps match the original'
  python3 scripts/compare-recovery-video.py "$tmp/green.mp4" "$tmp/recovered.mp4" "$tmp/red.mp4" > "$tmp/quality.json"
  python3 - "$tmp/quality.json" <<'PYQUALITY'
import json, sys
with open(sys.argv[1], encoding="utf-8") as report:
    good, wrong = json.load(report)["candidates"]
assert good["matchingDecodedFrames"] == good["matchingFramesAtSameTimestamp"] == 10
assert good["sameDecodedOrder"] and good["decodeStatus"] == "complete"
assert wrong["matchingDecodedFrames"] == 0 and wrong["decodeStatus"] == "complete"
PYQUALITY


  ffmpeg -v error -f lavfi -i 'sine=f=440:r=48000:d=1' -c:a aac -f adts "$tmp/original.aac"
  python3 - "$tmp" <<'PYAUDIO'
import pathlib, sys
root = pathlib.Path(sys.argv[1])
audio = (root / "original.aac").read_bytes()
(root / "damaged-audio.bin").write_bytes(bytes(65534) + audio + bytes(19) + audio[:-1])
PYAUDIO
  java -cp "$tmp" org.diemobile.recovery.AdtsRecoveryTest "$tmp/original.aac" \
    "$tmp/damaged-audio.bin" "$tmp/recovered.aac"
  cmp "$tmp/original.aac" "$tmp/recovered.aac"
  ffmpeg -v error -xerror -i "$tmp/recovered.aac" -f null -
  echo 'PASS: AAC exact bytes recovered across a gap and complete frames retained before truncation'

  ffmpeg -v error -f lavfi -i 'testsrc2=s=64x64:r=5:d=1' -c:v libx264 -g 30 -f h264 "$tmp/original.h264"
  python3 - "$tmp" <<'PYVIDEO'
import pathlib, sys
root = pathlib.Path(sys.argv[1])
avc = (root / "original.h264").read_bytes()
(root / "damaged-video.bin").write_bytes(bytes(65533)+b"\xff" + avc + b"\x00\x00\x00\x01\xff" + avc)
PYVIDEO
  java -cp "$tmp" org.diemobile.recovery.AnnexBRecoveryTest "$tmp/original.h264" \
    "$tmp/damaged-video.bin" "$tmp/recovered.h264"
  for file in original recovered; do
    ffmpeg -v error -xerror -f h264 -i "$tmp/$file.h264" -f framemd5 "$tmp/$file.avcframes"
  done
  test "$(grep -c '^0,' "$tmp/recovered.avcframes")" -eq 5
  cmp "$tmp/original.avcframes" "$tmp/recovered.avcframes"
  echo 'PASS: container-independent AVC recovery preserves all 5 decoded frame hashes'

  for kind in original reference different; do
    input='testsrc2=s=96x64:r=8:d=2'
    params=sps-id=0
    if [[ $kind != original ]]; then input='color=blue:s=96x64:r=8:d=2'; fi
    if [[ $kind == different ]]; then params=sps-id=3; fi
    ffmpeg -v error -f lavfi -i "$input" -c:v libx264 -g 8 -bf 2 -x264-params "$params" "$tmp/avcc-$kind.mp4"
  done
  python3 - "$tmp" <<'PYAVCC'
import pathlib, struct, sys
root = pathlib.Path(sys.argv[1])
original = (root / "avcc-original.mp4").read_bytes()
position = 0
while position < len(original):
    size, kind = struct.unpack_from(">I4s", original, position)
    assert 8 <= size <= len(original) - position
    if kind == b"moov":
        assert position + size == len(original)
        (root / "avcc-missing-moov.mp4").write_bytes(original[:position])
        break
    position += size
else:
    raise AssertionError("moov not found")
PYAVCC
  java -cp "$tmp" org.diemobile.recovery.AvcPayloadRecoveryTest "$tmp"
  for path in avcc-original.mp4 avcc-recovered.h264 avcc-prefix.h264; do
    ffmpeg -v error -xerror -i "$tmp/$path" -map 0:v:0 -f framemd5 - \
      | awk -F, '!/^#/ {gsub(/ /,"",$NF); print $NF}' > "$tmp/$path.hashes"
  done
  test "$(wc -l < "$tmp/avcc-recovered.h264.hashes")" -eq 16
  cmp "$tmp/avcc-original.mp4.hashes" "$tmp/avcc-recovered.h264.hashes"
  test "$(wc -l < "$tmp/avcc-prefix.h264.hashes")" -gt 0
  echo 'PASS: reference-assisted recovery of a missing-moov MP4 matches all 16 original video frames'

else
  java -cp "$tmp" org.diemobile.recovery.RecoveryTest
fi
