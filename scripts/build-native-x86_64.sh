#!/usr/bin/env bash
# Rebuild prebuilt/liblspatch-x86_64.so from the LSPatch source tree.
# Usage: build-native-x86_64.sh <lspatch-src> <android-ndk>
#
# The source tree needs its core submodule checked out (LSPosed,
# with its own submodules) and
# scripts/native/patch-loader-app-loader.patch applied. Verified
# 2026-12-19 with NDK r27c: the resulting library, packaged by
# scripts/make-host-patcher.py, starts the body on an x86_64
# redroid host (main process stays up, framework loads, main
# interface displays).
set -euo pipefail

SRC=$1
NDK=$2
BUILD=$(mktemp -d)

# The tree declares a cmake minimum below 3.5 in places; current
# cmake refuses those. Raise them in the working copy.
grep -rl 'cmake_minimum_required' "$SRC" --include=CMakeLists.txt |
while read -r file; do
  sed -i -E 's/(cmake_minimum_required[[:space:]]*\([[:space:]]*VERSION[[:space:]]+)[0-9]+\.[0-9]+(\.[0-9]+)?/\13.5/I' "$file"
done

cmake -S "$SRC/patch-loader/src/main/jni" -B "$BUILD" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=x86_64 \
  -DANDROID_PLATFORM=android-28 \
  -DCMAKE_BUILD_TYPE=Release \
  -DCORE_ROOT="$SRC/core/core/src/main/jni" \
  -DEXTERNAL_ROOT="$SRC/core/external" \
  -DANDROID_STL=none \
  -DCMAKE_CXX_STANDARD=23 \
  -DCMAKE_CXX_FLAGS="-fno-exceptions -fno-rtti -DFMT_EXCEPTIONS=0" \
  -DCMAKE_C_FLAGS="-fno-exceptions"
# Build only the library target; the fmt library target does not
# build against the bundled libc++ configuration and is not used.
cmake --build "$BUILD" --target lspatch -j 4

mkdir -p prebuilt
cp "$BUILD/liblspatch.so" prebuilt/liblspatch-x86_64.so
"$NDK"/toolchains/llvm/prebuilt/*/bin/llvm-strip --strip-all \
  prebuilt/liblspatch-x86_64.so
sha256sum prebuilt/liblspatch-x86_64.so
