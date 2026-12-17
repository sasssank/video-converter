#!/usr/bin/env bash
# Cross-compiles ffmpeg and ffprobe for arm64 Android, with libopus, dav1d and SVT-AV1.
set -euo pipefail
NDK="${ANDROID_NDK_LATEST_HOME:-${ANDROID_NDK_HOME:?NDK not found}}"
API=29
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$ROOT/build/native"
PREFIX="$WORK/prefix"
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
CC="$TC/aarch64-linux-android$API-clang"
mkdir -p "$WORK" "$PREFIX"
cd "$WORK"

clone() { [ -d "$3" ] || git clone --depth 1 --branch "$2" "$1" "$3"; }
clone https://github.com/xiph/opus.git v1.5.2 opus
clone https://github.com/videolan/dav1d.git 1.5.1 dav1d
clone https://gitlab.com/AOMediaCodec/SVT-AV1.git v2.3.0 svtav1
clone https://github.com/FFmpeg/FFmpeg.git n7.1.1 ffmpeg

CMAKE_ARGS=(-DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake"
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-$API -DCMAKE_BUILD_TYPE=Release
  -DCMAKE_INSTALL_PREFIX="$PREFIX" -DBUILD_SHARED_LIBS=OFF)

cmake -S opus -B opus/out "${CMAKE_ARGS[@]}"
cmake --build opus/out -j"$(nproc)" --target install

cmake -S svtav1 -B svtav1/out "${CMAKE_ARGS[@]}" -DBUILD_APPS=OFF -DBUILD_TESTING=OFF
cmake --build svtav1/out -j"$(nproc)" --target install

cat > android-arm64.txt <<CROSS
[binaries]
c = '$CC'
ar = '$TC/llvm-ar'
strip = '$TC/llvm-strip'
pkg-config = 'pkg-config'
[host_machine]
system = 'android'
cpu_family = 'aarch64'
cpu = 'aarch64'
endian = 'little'
CROSS
[ -f dav1d/out/build.ninja ] || meson setup dav1d/out dav1d --cross-file android-arm64.txt \
  --prefix "$PREFIX" --libdir lib --default-library static --buildtype release \
  -Denable_tools=false -Denable_tests=false
ninja -C dav1d/out install

cd ffmpeg
export PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig"
./configure \
  --target-os=android --arch=aarch64 --enable-cross-compile \
  --cc="$CC" --ar="$TC/llvm-ar" --nm="$TC/llvm-nm" --ranlib="$TC/llvm-ranlib" --strip="$TC/llvm-strip" \
  --pkg-config=pkg-config --pkg-config-flags=--static \
  --extra-cflags="-I$PREFIX/include" \
  --extra-ldflags="-L$PREFIX/lib -Wl,-z,max-page-size=16384" --extra-libs="-lm" \
  --enable-pic --disable-doc --disable-ffplay --disable-debug --disable-network \
  --enable-jni --enable-mediacodec --enable-libopus --enable-libdav1d --enable-libsvtav1
make -j"$(nproc)"

OUT="$ROOT/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$OUT"
cp ffmpeg "$OUT/libffmpeg.so"
cp ffprobe "$OUT/libffprobe.so"
"$TC/llvm-strip" "$OUT"/*.so
