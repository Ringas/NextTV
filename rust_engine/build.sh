#!/usr/bin/env bash
set -euo pipefail

# Build libnexttv_engine.so for Android and copy into the Android project.
# Prerequisites:
#   1. Android NDK (r25c or newer recommended)
#   2. cargo-ndk  (cargo install cargo-ndk)
#   3. Rust targets:
#        rustup target add aarch64-linux-android armv7-linux-androideabi
#
# Usage:
#   export ANDROID_NDK_HOME=/path/to/ndk
#   ./build.sh

ROOT="$(cd "$(dirname "$0")" && pwd)"
ANDROID_JNI_LIBS="${ROOT}/../app/src/main/jniLibs"

if [[ -z "${ANDROID_NDK_HOME:-}" && -z "${NDK_HOME:-}" ]]; then
  echo "ERROR: Please set ANDROID_NDK_HOME (or NDK_HOME) to your Android NDK path."
  exit 1
fi

export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$NDK_HOME}"

echo "==> Building Rust engine for Android (release)..."
echo "    NDK: $ANDROID_NDK_HOME"

# Prefer cargo-ndk if available
if command -v cargo-ndk >/dev/null 2>&1; then
  echo "Using cargo-ndk"
  cargo ndk \
    -t arm64-v8a \
    -t armeabi-v7a \
    -o "${ANDROID_JNI_LIBS}" \
    --platform 21 \
    build --release
else
  echo "cargo-ndk not found, falling back to manual cargo build"
  echo "Install it with:  cargo install cargo-ndk"

  # Manual path (user must have correct CC/AR in PATH from NDK toolchain)
  for target in aarch64-linux-android armv7-linux-androideabi; do
    echo "Building $target ..."
    cargo build --release --target "$target"
  done

  mkdir -p "${ANDROID_JNI_LIBS}/arm64-v8a"
  mkdir -p "${ANDROID_JNI_LIBS}/armeabi-v7a"

  cp -v "${ROOT}/target/aarch64-linux-android/release/libnexttv_engine.so" \
        "${ANDROID_JNI_LIBS}/arm64-v8a/" || true
  cp -v "${ROOT}/target/armv7-linux-androideabi/release/libnexttv_engine.so" \
        "${ANDROID_JNI_LIBS}/armeabi-v7a/" || true
fi

echo ""
echo "==> Done. Libraries should be in:"
echo "    ${ANDROID_JNI_LIBS}/arm64-v8a/libnexttv_engine.so"
echo "    ${ANDROID_JNI_LIBS}/armeabi-v7a/libnexttv_engine.so"
echo ""
echo "Next: open the Android project in Android Studio and run on a device/emulator."