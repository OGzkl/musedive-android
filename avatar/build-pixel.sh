#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
out=build/$1
mkdir -p "$out"
# A previous online build must not leak into an unverified build.
rm -f "$out"/*/libmusepixel.so "$out"/libmusepixel.{so,dylib}
[[ -e build/pixel/verified ]] || exit 0
sources=(-O2 -fPIC -fvisibility=hidden -Ibuild/pixel pixel_jni.c live.c build/pixel/muse_pixel.c -lm)
if [[ $1 == host ]]; then
    command -v cc >/dev/null || exit 0
    case $(uname -s) in
        # A Rosetta JDK may run tests even when cc defaults to Apple Silicon.
        Darwin) sources+=(-arch arm64 -arch x86_64); os=darwin; lib=libmusepixel.dylib ;;
        Linux) os=linux; lib=libmusepixel.so ;;
        *) exit 0 ;;
    esac
    cc -shared -I"$2/include" -I"$2/include/$os" "${sources[@]}" -o "$out/$lib"
else
    sdk=$2
    if command -v cygpath >/dev/null; then sdk=$(cygpath -u "$sdk"); fi
    clang=("$sdk"/ndk/"${MUSE_NDK_VERSION:-27.2.12479018}"/toolchains/llvm/prebuilt/*/bin/clang)
    if [[ ! -x $clang ]]; then
        echo "Muse avatar omitted: install NDK 27.2.12479018." >&2
        exit 0
    fi
    android_lib() {
        mkdir -p "$out/$1"
        "$clang" --target="${2}26" -shared -Wl,-z,max-page-size=16384 -Wl,-soname,libmusepixel.so \
            "${sources[@]}" -o "$out/$1/libmusepixel.so"
    }
    android_lib arm64-v8a aarch64-linux-android
    android_lib armeabi-v7a armv7a-linux-androideabi
    android_lib x86 i686-linux-android
    android_lib x86_64 x86_64-linux-android
fi
