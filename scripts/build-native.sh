#!/bin/bash
# Build the arm64-v8a native libraries: ncnn/RIFE pipeline + Rust JNI core.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NDK="${ANDROID_NDK_HOME:?set ANDROID_NDK_HOME to the NDK 25.2.9519653 path}"
BUILD_DIR="$ROOT/native/build/arm64-v8a"
JOBS="${JOBS:-$(nproc)}"

export PATH="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"

cmake -S "$ROOT/native" -B "$BUILD_DIR" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-26 \
  -DANDROID_STL=c++_shared \
  -DCMAKE_BUILD_TYPE=Release
cmake --build "$BUILD_DIR" --target rife_pipeline -j "$JOBS"

export RIFE_NATIVE_LIB_DIR="$BUILD_DIR"
command -v cargo >/dev/null || export PATH="$HOME/.cargo/bin:$PATH"
rustup target list --installed | grep -q aarch64-linux-android || \
  rustup target add aarch64-linux-android
(cd "$ROOT/native/rife-core" && cargo build --release --target aarch64-linux-android)

JNI_DIR="$ROOT/androidApp/src/main/jniLibs/arm64-v8a"
mkdir -p "$JNI_DIR"
cp "$ROOT"/native/ffmpeg/*.so \
  "$BUILD_DIR/librife_pipeline.so" \
  "$ROOT/native/rife-core/target/aarch64-linux-android/release/librife_core.so" \
  "$JNI_DIR"/
echo "Staged native libraries in $JNI_DIR"
