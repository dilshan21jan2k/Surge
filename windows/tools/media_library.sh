#!/bin/bash
# Builds Surge's sound and picture library: it makes MP3 files (LAME 3.100, LGPL) and looks into videos and songs for
# a picture and for plain sound (FFmpeg 7.1, LGPL: only its readers, nothing that needs the GPL).
#
#   tools/media_library.sh <unpacked ffmpeg> <unpacked lame-3.100> <work folder> windows|linux
set -e
abs() { (cd "$1" && pwd); }
FF=$(abs "$1"); LAME=$(abs "$2"); mkdir -p "$3"; WORK=$(abs "$3"); FOR=$4
HERE=$(abs "$(dirname "$0")/.."); D=$WORK/media-$FOR; mkdir -p "$D/ff"
J=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")/include
if [ "$FOR" = windows ]; then
    M=x86_64-w64-mingw32-; CC=${M}gcc-posix; OUT=$HERE/native/windows/surgemedia.dll
    CROSS="--enable-cross-compile --cross-prefix=$M --cc=$CC --target-os=mingw32 --arch=x86_64 --disable-pthreads --enable-w32threads"
    mkdir -p "$WORK/jni"; cp "$J/jni.h" "$WORK/jni/"
    printf '#pragma once\n#define JNIEXPORT __declspec(dllexport)\n#define JNIIMPORT __declspec(dllimport)\n#define JNICALL __stdcall\ntypedef long jint;\ntypedef __int64 jlong;\ntypedef signed char jbyte;\n' > "$WORK/jni/jni_md.h"
    JNI="-I$WORK/jni"; LINK="-static -Wl,--gc-sections -s -lbcrypt -lws2_32 -luser32"
else
    CC=cc; OUT=$HERE/native/linux/libsurgemedia.so; CROSS=; JNI="-I$J -I$J/linux"; LINK="-fPIC -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-Bsymbolic -s -lm -lpthread"
fi
if [ ! -f "$D/ff/done" ]; then
    (cd "$D/ff" && "$FF/configure" $CROSS --enable-pic --disable-everything --disable-programs --disable-doc --disable-network --disable-autodetect --disable-debug \
        --disable-avdevice --disable-avfilter --disable-postproc --enable-swscale --enable-swresample --extra-cflags="-ffunction-sections -fdata-sections" \
        --enable-demuxer=mov,matroska,mpegts,mpegps,avi,flv,asf,ogg,mp3,aac,flac,wav \
        --enable-decoder=h264,hevc,vp8,vp9,mpeg4,mpeg2video,mpeg1video,h263,flv,wmv1,wmv2,wmv3,vc1,msmpeg4v2,msmpeg4v3,mjpeg,aac,aac_latm,opus,vorbis,mp3,mp3float,flac,alac,ac3,eac3,pcm_s16le \
        --enable-parser=h264,hevc,vp8,vp9,mpeg4video,mpegvideo,h263,vc1,aac,aac_latm,opus,vorbis,mpegaudio,flac,ac3 --enable-bsf=vp9_superframe_split,h264_mp4toannexb &&
        make -j"${JOBS:-$(nproc)}" && touch done) > "$D/ffmpeg.log" 2>&1 || { tail -20 "$D/ffmpeg.log"; exit 1; }
fi
# What LAME's own configure would find out.
cat > "$D/config.h" <<'C'
#define HAVE_ERRNO_H 1
#define HAVE_FCNTL_H 1
#define HAVE_LIMITS_H 1
#define HAVE_STDINT_H 1
#define HAVE_STRCHR 1
#define HAVE_MEMCPY 1
#define HAVE_STRING_H 1
#define HAVE_SYS_TYPES_H 1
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
mkdir -p "$(dirname "$OUT")"; L="$D/ff"
$CC -shared -fPIC -O3 -DNDEBUG -DHAVE_CONFIG_H -w -fvisibility=hidden -ffunction-sections -fdata-sections -I"$D" -I"$LAME/include" -I"$LAME/libmp3lame" $JNI -I"$FF" -I"$L" \
    "$LAME"/libmp3lame/*.c "$HERE/native/lame.c" "$HERE/native/media.c" \
    "$L/libavformat/libavformat.a" "$L/libavcodec/libavcodec.a" "$L/libswscale/libswscale.a" "$L/libswresample/libswresample.a" "$L/libavutil/libavutil.a" $LINK -o "$OUT"
ls -la "$OUT"
