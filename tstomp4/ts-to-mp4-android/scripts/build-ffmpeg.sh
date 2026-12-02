#!/usr/bin/env bash
set -euo pipefail

FFMPEG_VERSION="9.0.1"
FFMPEG_SHA256="cf38e0e28c7e5605942c4a77755349b0145804a397af37eb1fb4c77cb237f635"
MIN_API="26"
NDK_VERSION="28.2.13676358"
REQUESTED_ABIS="${TS2MP4_ABIS:-arm64-v8a}"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --abi)
      [[ $# -ge 2 ]] || { echo "--abi requires a value" >&2; exit 2; }
      REQUESTED_ABIS="$2"
      shift 2
      ;;
    *)
      echo "Unknown argument: $1" >&2
      exit 2
      ;;
  esac
done

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [[ -z "${ANDROID_SDK_ROOT}" ]]; then
  echo "ANDROID_SDK_ROOT or ANDROID_HOME must point to an Android SDK" >&2
  exit 1
fi

NDK_ROOT="${ANDROID_NDK_ROOT:-${ANDROID_SDK_ROOT}/ndk/${NDK_VERSION}}"
if [[ ! -d "${NDK_ROOT}" ]]; then
  echo "NDK ${NDK_VERSION} was not found at ${NDK_ROOT}" >&2
  exit 1
fi

HOST_TAG="linux-x86_64"
case "$(uname -s)" in
  Darwin) HOST_TAG="darwin-x86_64" ;;
  Linux) HOST_TAG="linux-x86_64" ;;
  CYGWIN*|MINGW*|MSYS*) HOST_TAG="windows-x86_64" ;;
  *) echo "Run this script on Linux, macOS, or WSL" >&2; exit 1 ;;
esac

TOOLCHAIN="${NDK_ROOT}/toolchains/llvm/prebuilt/${HOST_TAG}"
WORK_DIR="${ROOT_DIR}/.ffmpeg-build"
ARCHIVE="${WORK_DIR}/ffmpeg-${FFMPEG_VERSION}.tar.xz"
SOURCE_DIR="${WORK_DIR}/ffmpeg-${FFMPEG_VERSION}"
OUTPUT_ROOT="${ROOT_DIR}/media-core/src/main/cpp/ffmpeg"
mkdir -p "${WORK_DIR}" "${OUTPUT_ROOT}"

if [[ ! -f "${ARCHIVE}" ]]; then
  curl --fail --location --retry 3 "https://ffmpeg.org/releases/ffmpeg-${FFMPEG_VERSION}.tar.xz" --output "${ARCHIVE}"
fi
echo "${FFMPEG_SHA256}  ${ARCHIVE}" | sha256sum --check

if [[ ! -d "${SOURCE_DIR}" ]]; then
  tar -xf "${ARCHIVE}" -C "${WORK_DIR}"
fi

build_one() {
  local abi="$1"
  local arch="$2"
  local clang_triple="$3"
  local binutils_triple="$4"
  local extra_cflags="$5"
  # Separate PIC-safe objects from older assembly-enabled build directories.
  local build_dir="${WORK_DIR}/build-${abi}-pic"
  local prefix="${OUTPUT_ROOT}/${abi}"
  local cc="${TOOLCHAIN}/bin/${clang_triple}${MIN_API}-clang"
  local cxx="${TOOLCHAIN}/bin/${clang_triple}${MIN_API}-clang++"
  local ar="${TOOLCHAIN}/bin/llvm-ar"
  local ranlib="${TOOLCHAIN}/bin/llvm-ranlib"
  local strip="${TOOLCHAIN}/bin/llvm-strip"
  local nm="${TOOLCHAIN}/bin/llvm-nm"
  local host_cc="cc"
  if [[ "${HOST_TAG}" == "windows-x86_64" ]]; then
    local wrapper="${ROOT_DIR}/scripts/cygwin-tool-wrapper.sh"
    cc="${wrapper} ${TOOLCHAIN}/bin/clang.exe --target=${clang_triple}${MIN_API}"
    cxx="${wrapper} ${TOOLCHAIN}/bin/clang++.exe --target=${clang_triple}${MIN_API}"
    ar="${wrapper} ${TOOLCHAIN}/bin/llvm-ar.exe"
    ranlib="${wrapper} ${TOOLCHAIN}/bin/llvm-ranlib.exe"
    strip="${wrapper} ${TOOLCHAIN}/bin/llvm-strip.exe"
    nm="${wrapper} ${TOOLCHAIN}/bin/llvm-nm.exe"
  fi
  mkdir -p "${build_dir}" "${prefix}"

  pushd "${build_dir}" >/dev/null
  "${SOURCE_DIR}/configure" \
    --prefix="${prefix}" \
    --target-os=android \
    --arch="${arch}" \
    --enable-cross-compile \
    --cc="${cc}" \
    --cxx="${cxx}" \
    --host-cc="${host_cc}" \
    --ar="${ar}" \
    --ranlib="${ranlib}" \
    --strip="${strip}" \
    --nm="${nm}" \
    --sysroot="${TOOLCHAIN}/sysroot" \
    --extra-cflags="-O3 -fPIC ${extra_cflags}" \
    --extra-ldflags="-Wl,-z,max-page-size=16384" \
    --disable-everything \
    --disable-programs \
    --disable-doc \
    --disable-network \
    --disable-autodetect \
    --disable-shared \
    --enable-static \
    --enable-small \
    --enable-pic \
    --disable-asm \
    --disable-avdevice \
    --disable-avfilter \
    --disable-swscale \
    --enable-avformat \
    --enable-avcodec \
    --enable-avutil \
    --enable-swresample \
    --enable-protocol=file,pipe \
    --enable-demuxer=mpegts,mov,aac,ac3,eac3,mp3 \
    --enable-muxer=mp4,mov,adts \
    --enable-parser=h264,hevc,mpegvideo,aac,mpegaudio,ac3 \
    --enable-decoder=h264,hevc,mpeg2video,aac,mp2,mp3,ac3,eac3 \
    --enable-encoder=aac \
    --enable-bsf=aac_adtstoasc,extract_extradata,h264_metadata,hevc_metadata
  make -j"$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)"
  make install
  popd >/dev/null
}

IFS=',' read -ra ABI_LIST <<< "${REQUESTED_ABIS}"
for abi in "${ABI_LIST[@]}"; do
  case "${abi}" in
    arm64-v8a) build_one "arm64-v8a" "aarch64" "aarch64-linux-android" "aarch64-linux-android" "" ;;
    armeabi-v7a) build_one "armeabi-v7a" "arm" "armv7a-linux-androideabi" "arm-linux-androideabi" "-march=armv7-a -mfloat-abi=softfp -mfpu=neon" ;;
    x86_64) build_one "x86_64" "x86_64" "x86_64-linux-android" "x86_64-linux-android" "-march=x86-64" ;;
    *) echo "Unsupported ABI: ${abi}" >&2; exit 2 ;;
  esac
done

cp "${ARCHIVE}" "${ROOT_DIR}/ffmpeg-${FFMPEG_VERSION}-source.tar.xz"
echo "FFmpeg ${FFMPEG_VERSION} built for ${REQUESTED_ABIS}"
