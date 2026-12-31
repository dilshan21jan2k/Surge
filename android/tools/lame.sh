#!/bin/bash
# Builds the MP3 encoder: LAME 3.100 (LGPL) with app/src/main/cpp/lame.c around it.
#
#   tools/lame.sh <unpacked lame-3.100> <android-ndk> [abi ...]      for phones, into app/src/main/jniLibs
#   tools/lame.sh <unpacked lame-3.100> host                         for the tests, into app/src/test/native
set -e
LAME=$(cd "$1" && pwd); NDK=$2; shift 2
HERE=$(cd "$(dirname "$0")/.." && pwd)
WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT
# What LAME's own configure would find out on Android and on Linux.
cat > "$WORK/config.h" <<'C'
#define HAVE_ERRNO_H 1
#define HAVE_FCNTL_H 1
#define HAVE_LIMITS_H 1
#define HAVE_STDINT_H 1
#define HAVE_STRCHR 1
#define HAVE_MEMCPY 1
#define HAVE_STRING_H 1
#define HAVE_SYS_TYPES_H 1
#define HAVE_UNISTD_H 1
#define PROTOTYPES 1
#define STDC_HEADERS 1
#define TAKEHIRO_IEEE754_HACK 1
#define USE_FAST_LOG 1
#define LAME_LIBRARY_BUILD 1
#define PACKAGE "lame"
#define VERSION "3.100"
#include <stdint.h>
typedef float ieee754_float32_t;
typedef double ieee754_float64_t;
C
build() { # compiler, output, more flags
    mkdir -p "$(dirname "$2")"
    $1 $3 -shared -fPIC -O3 -DNDEBUG -DHAVE_CONFIG_H -w -fvisibility=hidden -ffunction-sections -fdata-sections \
        -I"$WORK" -I"$LAME/include" -I"$LAME/libmp3lame" "$LAME"/libmp3lame/*.c "$HERE/app/src/main/cpp/lame.c" \
        -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,-soname,libsurgelame.so -s -lm -o "$2"
    ls -la "$2"
}
if [ "$NDK" = host ]; then
    J=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")/include
    build "${CC:-cc}" "$HERE/app/src/test/native/libsurgelame.so" "-I$J -I$J/linux"
    exit
fi
BIN=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
for ABI in ${@:-arm64-v8a armeabi-v7a}; do
    case $ABI in arm64-v8a) T=aarch64-linux-android29;; armeabi-v7a) T=armv7a-linux-androideabi29;; x86_64) T=x86_64-linux-android29;; *) echo "$ABI?"; exit 1;; esac
    build "$BIN/clang --target=$T" "$HERE/app/src/main/jniLibs/$ABI/libsurgelame.so" &
    P="$P $!"
done
for p in $P; do wait $p; done
