#!/usr/bin/env bash
# Cross-compiles ffmpeg and ffprobe for arm64 Android, with libopus, dav1d, SVT-AV1, x264, x265 (10-bit) and zimg (HDR tone mapping).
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
clone https://code.videolan.org/videolan/x264.git stable x264
clone https://bitbucket.org/multicoreware/x265_git.git 4.1 x265
[ -d zimg ] || git clone --depth 1 --branch release-3.0.5 --recurse-submodules --shallow-submodules https://github.com/sekrit-twc/zimg.git zimg

CMAKE_ARGS=(-DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake"
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-$API -DCMAKE_BUILD_TYPE=Release
  -DCMAKE_INSTALL_PREFIX="$PREFIX" -DBUILD_SHARED_LIBS=OFF)

cmake -S opus -B opus/out "${CMAKE_ARGS[@]}"
cmake --build opus/out -j"$(nproc)" --target install

cmake -S svtav1 -B svtav1/out "${CMAKE_ARGS[@]}" -DBUILD_APPS=OFF -DBUILD_TESTING=OFF
cmake --build svtav1/out -j"$(nproc)" --target install

# x265 is built for 10-bit only: 8-bit H.265 uses the phone's hardware encoder.
X265_ARGS=("${CMAKE_ARGS[@]}" -DENABLE_SHARED=OFF -DENABLE_CLI=OFF -DHIGH_BIT_DEPTH=ON -DENABLE_TESTS=OFF
  -DCMAKE_SYSTEM_PROCESSOR=aarch64 -DCROSS_COMPILE_ARM64=ON -DCMAKE_ASM_COMPILER="$CC")
# NEON assembly makes x265 much faster; if it will not assemble, fall back to the C code.
if ! { cmake -S x265/source -B x265/out "${X265_ARGS[@]}" && cmake --build x265/out -j"$(nproc)" --target install; }; then
  echo "x265 NEON build failed, building without assembly"
  rm -rf x265/out
  cmake -S x265/source -B x265/out "${X265_ARGS[@]}" -DENABLE_ASSEMBLY=OFF
  cmake --build x265/out -j"$(nproc)" --target install
fi

# x264 with both 8-bit and 10-bit support in one library.
( cd x264 && CC="$CC" AR="$TC/llvm-ar" RANLIB="$TC/llvm-ranlib" STRIP="$TC/llvm-strip" ./configure --prefix="$PREFIX" --host=aarch64-linux-android --enable-static --enable-pic --disable-cli \
    --disable-opencl --bit-depth=all --chroma-format=420 --extra-cflags="-O2" \
  && make -j"$(nproc)" && make install )

# zimg provides the zscale filter used for HDR to SDR tone mapping.
( cd zimg && ./autogen.sh && CC="$CC" CXX="$CC++" AR="$TC/llvm-ar" RANLIB="$TC/llvm-ranlib" ./configure --prefix="$PREFIX" --host=aarch64-linux-android --enable-static --disable-shared \
    && make -j"$(nproc)" && make install )

# Android has no libstdc++; the C++ libraries are linked statically below instead.
sed -i 's/-l-l:libunwind.a//g; s/-l:libunwind.a//g; s/-lstdc++//g; s/-lc++//g' "$PREFIX"/lib/pkgconfig/*.pc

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

cat "$PREFIX"/lib/pkgconfig/x265.pc || true
cd ffmpeg
export PKG_CONFIG_LIBDIR="$PREFIX/lib/pkgconfig"
./configure \
  --target-os=android --arch=aarch64 --enable-cross-compile \
  --cc="$CC" --ar="$TC/llvm-ar" --nm="$TC/llvm-nm" --ranlib="$TC/llvm-ranlib" --strip="$TC/llvm-strip" \
  --pkg-config=pkg-config --pkg-config-flags=--static \
  --extra-cflags="-I$PREFIX/include" \
  --extra-ldflags="-L$PREFIX/lib -Wl,-z,max-page-size=16384" --extra-libs="-lm -lc++_static -lc++abi" \
  --enable-pic --disable-doc --disable-ffplay --disable-debug --disable-network \
  --enable-gpl --enable-jni --enable-mediacodec --enable-libopus --enable-libdav1d --enable-libsvtav1 \
  --enable-libx264 --enable-libx265 --enable-libzimg || { grep -B3 -A12 -i 'x265' ffbuild/config.log | tail -60; exit 1; }
make -j"$(nproc)"

OUT="$ROOT/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$OUT"
cp ffmpeg "$OUT/libffmpeg.so"
cp ffprobe "$OUT/libffprobe.so"
"$TC/llvm-strip" "$OUT"/*.so
