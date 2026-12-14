#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
set -euo pipefail
cd "$(dirname "$0")/.."
root=$PWD
mode=${1:-android}
if [[ $mode != android && $mode != host ]]; then
  echo 'Usage: bash scripts/build-recovery-decode.sh [android|host]' >&2
  exit 1
fi
python3 scripts/fetch-mpv-sources.py --ffmpeg-only
cache=$(realpath "${MPV_SOURCE_DIR:-$root/vendor/mpv-source-cache}")
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/source" "$work/configured"
tar -xzf "$cache/ffmpeg.tar" -C "$work/source" --strip-components=1
options=(--disable-all --disable-autodetect --disable-network --disable-asm --enable-pic
  --enable-avcodec --enable-avformat --enable-avutil --enable-demuxer=aac,h264,mov
  --enable-muxer=mp4 --enable-decoder=aac,h264 --enable-parser=aac,h264)

if [[ $mode == android ]]; then
  sdk="${ANDROID_HOME:?Set ANDROID_HOME}"
  ndk="${ANDROID_NDK_HOME:-$sdk/ndk/28.2.13676358}"
  llvm="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
  cc="$llvm/aarch64-linux-android26-clang"
  output="$root/app/build/generated-mpv-jni/arm64-v8a"
  # The existing build-mpv.sh stages the exact runtime that matches these headers.
  [[ -f "$output/libavformat.so" && -f "$output/libavcodec.so" && -f "$output/libavutil.so" ]]
  options+=(--enable-cross-compile --target-os=android --arch=aarch64
    --ar="$llvm/llvm-ar" --nm="$llvm/llvm-nm" --ranlib="$llvm/llvm-ranlib" --strip="$llvm/llvm-strip")
  linkage=(-L"$output" -lavformat -lavcodec -lavutil -Wl,-rpath-link,"$output"
    -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384)
else
  cc=${CC:-cc}
  jdk=${JAVA_HOME:?Set JAVA_HOME to JDK 17}
  output="$root/app/build/host-recovery-decode"
  linkage=(-I"$jdk/include" -I"$jdk/include/linux" -Wl,--exclude-libs,ALL
    libavformat/libavformat.a libavcodec/libavcodec.a libavutil/libavutil.a -lm -pthread)
fi

mkdir -p "$output"
cd "$work/configured"
"$work/source/configure" --cc="$cc" "${options[@]}" > configure-output.log || {
  cat configure-output.log >&2
  exit 1
}
if [[ $mode == host ]]; then
  make -s -j4 libavformat/libavformat.a libavcodec/libavcodec.a libavutil/libavutil.a > make-output.log 2>&1 || {
    tail -100 make-output.log >&2
    exit 1
  }
fi
"$cc" -std=c11 -O2 -fPIC -shared -Wall -Wextra -Werror -I. -I"$work/source" \
  "$root/media-engine/recovery-decode.c" "$root/media-engine/recovery-remux.c" \
  "${linkage[@]}" -Wl,-z,defs -o "$work/libdierecovery.so"
mv "$work/libdierecovery.so" "$output/libdierecovery.so"
echo "Built $mode libav recovery adapter against the pinned FFmpeg public headers."
