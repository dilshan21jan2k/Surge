#!/bin/bash
# Builds the torrent library, libtorrent4j.so: libtorrent's stable release under libtorrent4j's Java classes.
#
# libtorrent4j's own ready-made library (2.1.0-39) holds an unfinished libtorrent from before 2.1.0, in which a torrent
# could be freed on the wrong thread (while its status was being read) and damage memory that is still in use. The
# app then crashed. libtorrent 2.1.3 frees torrents on its own thread only.
#
# torrent_library/fixes holds fixes from libtorrent's stable branch (RC_2_1) made after the release: connections that
# broke off under load (uTP), good torrents given up with "v1 and v2 hashes do not describe the same data" (0020), the most
# reliable people taken for the worst (0023), and small faults in choosing pieces, DHT, UDP trackers and starting magnet
# links. They are applied to the source once. Drop them when moving to a release that has them.
# 0021, 0022 and 0025 are Surge's own and have to stay: what they do is written in them.
#
#   tools/torrent_library.sh <libtorrent> <libtorrent4j> <boost> <openssl> <work folder> <android-ndk> [abi ...]
#   tools/torrent_library.sh <libtorrent> <libtorrent4j> <boost> <openssl> <work folder> host      for the tests
#   tools/torrent_library.sh <libtorrent> <libtorrent4j> <boost> <openssl> <work folder> windows   for Windows (mingw-w64)
#
# The sources, unpacked: libtorrent v2.1.3 with deps/try_signal, libtorrent4j v2.1.0-39 (the same version as in
# build.gradle.kts), Boost 1.90.0, OpenSSL 3.5.5. The libraries go into native/windows and, for the tests, native/linux. FLAGS="-fsanitize=address" and the like build a checking version for the tests.
set -e
abs() { (cd "$1" && pwd); }
LT=$(abs "$1"); L4J=$(abs "$2"); BOOST=$(abs "$3"); SSL=$(abs "$4"); mkdir -p "$5"; WORK=$(abs "$5"); NDK=$6; shift 6
HERE=$(abs "$(dirname "$0")/..")
JOBS=${JOBS:-$(nproc)}
SSL_OFF="no-shared no-tests no-apps no-docs no-deprecated no-engine no-module no-legacy no-comp no-ssl3 no-weak-ssl-ciphers no-quic"

if [ ! -f "$LT/.surge-fixes" ]; then
    grep -q 'LIBTORRENT_VERSION "2.1.3.0"' "$LT/include/libtorrent/version.hpp" || { echo "$LT is not libtorrent 2.1.3"; exit 1; }
    for P in "$HERE"/tools/torrent_library/fixes/*.patch; do patch -d "$LT" -p1 -s -N --no-backup-if-mismatch < "$P" || { echo "does not fit: $P"; exit 1; }; done
    touch "$LT/.surge-fixes"
fi
python3 -I "$HERE/tools/torrent_bridge.py" "$L4J/swig/libtorrent_jni.cpp" "$WORK/bridge.cpp"

build() { # name, OpenSSL's name for the target, output file, cmake options ...
    local NAME=$1 TARGET=$2 OUT=$3 API=; shift 3
    local DIR=$WORK/$NAME; mkdir -p "$DIR/ssl" "$DIR/lt"
    if [ ! -f "$DIR/out/lib/libssl.a" ]; then
        case $TARGET in android*) API=-D__ANDROID_API__=29;; esac
        (cd "$DIR/ssl" && "$SSL/Configure" $TARGET $API $SSL_OFF -fPIC -fvisibility=hidden -fstack-protector-strong --prefix="$DIR/out" --libdir=lib &&
            make -j"$JOBS" build_libs && make install_dev) > "$DIR/ssl.log" 2>&1 || { tail -20 "$DIR/ssl.log"; return 1; }
    fi
    cmake -G Ninja -S "$HERE/tools/torrent_library" -B "$DIR/lt" -DCMAKE_BUILD_TYPE=Release "$@" -DCMAKE_CXX_FLAGS="$FLAGS" \
        -DLIBTORRENT="$LT" -DBRIDGE="$WORK/bridge.cpp" -DBRIDGE_INCLUDE="$L4J/swig" -DBOOST="$BOOST" -DSSL="$DIR/out" > "$DIR/cmake.log" 2>&1 || { tail -20 "$DIR/cmake.log"; return 1; }
    ninja -C "$DIR/lt" -j"$JOBS" torrent4j > "$DIR/ninja.log" 2>&1 || { grep -m20 "error\|undefined\|FAILED" "$DIR/ninja.log"; return 1; }
    mkdir -p "$(dirname "$OUT")"; cp "$DIR/lt/libtorrent4j.${OUT##*.}" "$OUT"; cp "$OUT" "$DIR/unstripped.${OUT##*.}"
}
J=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")/include
if [ "$NDK" = host ]; then
    build host linux-x86_64 "$HERE/native/linux/libtorrent4j.so" -DJNI="$J;$J/linux"
    [ -n "$FLAGS" ] || strip --strip-unneeded "$HERE/native/linux/libtorrent4j.so"
    ls -la "$HERE/native/linux/libtorrent4j.so"
    exit
fi
if [ "$NDK" = windows ]; then
    # JNI's header for Windows differs in three lines only.
    mkdir -p "$WORK/jni"; cp "$J/jni.h" "$WORK/jni/"
    printf '#pragma once\n#define JNIEXPORT __declspec(dllexport)\n#define JNIIMPORT __declspec(dllimport)\n#define JNICALL __stdcall\ntypedef long jint;\ntypedef __int64 jlong;\ntypedef signed char jbyte;\n' > "$WORK/jni/jni_md.h"
    M=x86_64-w64-mingw32
    export CC=$M-gcc-posix CXX=$M-g++-posix AR=$M-ar RANLIB=$M-ranlib RC=$M-windres
    build windows mingw64 "$HERE/native/windows/libtorrent4j.dll" -DJNI="$WORK/jni" -DCMAKE_SYSTEM_NAME=Windows -DCMAKE_SYSTEM_PROCESSOR=AMD64 -DCMAKE_RC_COMPILER=$M-windres
    $M-strip --strip-unneeded "$HERE/native/windows/libtorrent4j.dll"; ls -la "$HERE/native/windows/libtorrent4j.dll"
    exit
fi
export ANDROID_NDK_ROOT=$(abs "$NDK"); BIN=$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin; export PATH=$BIN:$PATH
for ABI in ${@:-arm64-v8a armeabi-v7a}; do
    case $ABI in arm64-v8a) T=android-arm64;; armeabi-v7a) T=android-arm;; x86_64) T=android-x86_64;; *) echo "$ABI?"; exit 1;; esac
    OUT=$HERE/app/src/main/jniLibs/$ABI/libtorrent4j.so
    build "$ABI" $T "$OUT" -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_ROOT/build/cmake/android.toolchain.cmake" -DANDROID_ABI="$ABI" -DANDROID_PLATFORM=29 -DANDROID_STL=c++_static
    "$BIN/llvm-strip" --strip-unneeded "$OUT"; ls -la "$OUT"
done
