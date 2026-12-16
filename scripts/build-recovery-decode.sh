#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
set -euo pipefail
cd "$(dirname "$0")/.."
root=$PWD
mode=${1:-android}
if [[ $mode != android && $mode != runtime && $mode != host ]]; then
  echo 'Usage: bash scripts/build-recovery-decode.sh [android|runtime|host]' >&2
  exit 1
fi
python3 scripts/fetch-mpv-sources.py --ffmpeg-only
cache=$(realpath "${MPV_SOURCE_DIR:-$root/vendor/mpv-source-cache}")
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/source" "$work/configured"
tar -xzf "$cache/ffmpeg.tar" -C "$work/source" --strip-components=1
options=(--disable-all --disable-autodetect --disable-network --disable-debug --enable-pic
  --enable-gpl --enable-version3 --enable-static --disable-shared
  --enable-avcodec --enable-avformat --enable-avutil --enable-demuxer=aac,h264,mov
  --enable-muxer=mp4 --enable-decoder=aac,h264 --enable-parser=aac,h264)

if [[ $mode != host ]]; then
  sdk="${ANDROID_HOME:?Set ANDROID_HOME}"
  ndk="${ANDROID_NDK_HOME:-$sdk/ndk/28.2.13676358}"
  llvm="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
  if [[ $mode == runtime ]]; then
    arch=x86_64
    output="$root/runtime-worker/build/generated-recovery-jni/x86_64"
    options+=(--disable-asm)
  else
    arch=aarch64
    output="$root/app/build/generated-mpv-jni/arm64-v8a"
  fi
  cc="$llvm/$arch-linux-android26-clang"
  options+=(--enable-cross-compile --target-os=android --arch="$arch"
    --ar="$llvm/llvm-ar" --nm="$llvm/llvm-nm" --ranlib="$llvm/llvm-ranlib" --strip="$llvm/llvm-strip")
  linkage=(-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384)
else
  cc=${CC:-cc}
  jdk=${JAVA_HOME:?Set JAVA_HOME to JDK 17}
  output="$root/app/build/host-recovery-decode"
  options+=(--disable-asm)
  linkage=(-I"$jdk/include" -I"$jdk/include/linux")
fi

mkdir -p "$output"
cd "$work/configured"
"$work/source/configure" --cc="$cc" "${options[@]}" > configure-output.log || {
  cat configure-output.log >&2
  exit 1
}
# The official MPV runtime enables the MOV muxer but omits MP4. Keep a private,
# source-built recovery configuration on both platforms. Never resolve FFmpeg
# symbols against the player libraries in the same process.
for component in MP4_MUXER MOV_DEMUXER H264_DEMUXER AAC_DEMUXER H264_DECODER AAC_DECODER; do
  grep -qx "#define CONFIG_${component} 1" config_components.h || {
    echo "Required FFmpeg component unavailable: $component" >&2
    exit 1
  }
done
archives=(libavformat/libavformat.a libavcodec/libavcodec.a libavutil/libavutil.a)
make -s -j4 "${archives[@]}" > make-output.log 2>&1 || {
  tail -100 make-output.log >&2
  exit 1
}
linkage+=(-Wl,--exclude-libs,ALL "${archives[@]}" -lm -pthread)
"$cc" -std=c11 -O2 -fPIC -shared -Wall -Wextra -Werror -I. -I"$work/source" \
  "$root/media-engine/recovery-decode.c" "$root/media-engine/recovery-remux.c" \
  "${linkage[@]}" -Wl,-z,defs -o "$work/libdierecovery.so"
mv "$work/libdierecovery.so" "$output/libdierecovery.so"
echo "Built $mode recovery adapter with a private pinned FFmpeg and MP4 muxer."
