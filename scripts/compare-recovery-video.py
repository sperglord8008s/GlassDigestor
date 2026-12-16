#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Compare decoded video from local recovery fixtures against a known original."""
import argparse
from collections import Counter
from fractions import Fraction
import json
from pathlib import Path
import re
import subprocess
import sys


def capture(path, frame_limit, timeout):
    source = Path(path).resolve(strict=True)
    if not source.is_file():
        raise ValueError(f"Expected a regular file: {source}")
    command = [
        "ffmpeg", "-nostdin", "-hide_banner", "-v", "error", "-xerror",
        "-protocol_whitelist", "file", "-format_whitelist",
        "mov,mp4,m4a,3gp,3g2,mj2,h264,hevc,mpegts,matroska,webm,avi",
        "-threads", "1", "-i", str(source), "-map", "0:v:0",
        "-vsync", "0", "-threads", "1", "-frames:v", str(frame_limit + 1),
        "-f", "framehash", "-hash", "sha256", "-",
    ]
    try:
        result = subprocess.run(command, capture_output=True, text=True, timeout=timeout, check=False)
        status = "decode-error" if result.returncode else "complete"
        output, diagnostic = result.stdout, result.stderr
    except subprocess.TimeoutExpired as error:
        status = "timeout"
        output = (error.stdout or b"").decode("utf-8", "replace")
        diagnostic = (error.stderr or b"").decode("utf-8", "replace")

    time_base = None
    geometry = {}
    frames = []
    for line in output.splitlines():
        if line.startswith("#tb 0:"):
            time_base = Fraction(line.split(":", 1)[1].strip())
        elif line.startswith(("#dimensions 0:", "#sar 0:")):
            key, value = line.split(":", 1)
            geometry[key.split()[0][1:]] = value.strip()
        elif not line.startswith("#"):
            fields = [field.strip() for field in line.split(",")]
            if len(fields) != 6 or not re.fullmatch("[0-9a-f]{64}", fields[5]):
                continue
            pts = Fraction(int(fields[2])) * time_base if time_base is not None else None
            frames.append(((int(fields[4]), fields[5]), pts))
    if len(frames) > frame_limit and status == "complete":
        status = "frame-limit"
    return {
        "file": str(source), "decodeStatus": status, "geometry": geometry,
        "diagnostic": diagnostic[:4096],
    }, frames[:frame_limit]


def compare(reference_meta, reference, candidate_meta, candidate):
    if reference_meta["geometry"] != candidate_meta["geometry"]:
        return {"comparisonStatus": "geometry-differs"}
    expected = Counter(frame for frame, _ in reference)
    observed = Counter(frame for frame, _ in candidate)
    matched = sum((expected & observed).values())
    timed = Counter((frame, pts) for frame, pts in reference if pts is not None)
    timed_observed = Counter((frame, pts) for frame, pts in candidate if pts is not None)
    return {
        "comparisonStatus": "compared",
        "matchingDecodedFrames": matched,
        "matchingFramesAtSameTimestamp": sum((timed & timed_observed).values()),
        "missingOriginalFramesInObservedScope": len(reference) - matched,
        "additionalCandidateFramesInObservedScope": len(candidate) - matched,
        "sameDecodedOrder": bool(reference) and
        [frame for frame, _ in reference] == [frame for frame, _ in candidate],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("original")
    parser.add_argument("candidates", nargs="+")
    parser.add_argument("--frame-limit", type=int, default=10000)
    parser.add_argument("--timeout", type=int, default=120, help="Seconds per input")
    args = parser.parse_args()
    if not 1 <= args.frame_limit <= 100000 or not 1 <= args.timeout <= 3600:
        parser.error("Frame limit must be 1–100000 and timeout 1–3600 seconds")
    try:
        engine = subprocess.check_output(["ffmpeg", "-version"], text=True, timeout=10).splitlines()[0]
        baseline, original = capture(args.original, args.frame_limit, args.timeout)
        if not original or baseline["decodeStatus"] not in ("complete", "frame-limit"):
            raise ValueError(f"Reference decode invalid: {baseline}")
        baseline["decodedFramesCounted"] = len(original)
        candidates = []
        for filename in args.candidates:
            metadata, frames = capture(filename, args.frame_limit, args.timeout)
            metadata["decodedFramesCounted"] = len(frames)
            metadata.update(compare(baseline, original, metadata, frames))
            candidates.append(metadata)
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        parser.exit(2, f"{error}\n")
    json.dump({
        "schema": "org.diemobile.glass-recover-video-comparison",
        "schemaVersion": 1, "ffmpeg": engine,
        "scope": "First video stream, strict software decode. Counts cover only observed frames.",
        "frameLimitPerInput": args.frame_limit, "timeoutSecondsPerInput": args.timeout,
        "original": baseline, "candidates": candidates,
    }, sys.stdout, indent=2)
    print()


if __name__ == "__main__":
    main()
