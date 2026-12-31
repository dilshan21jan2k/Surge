#!/bin/bash
# Builds Surge.exe and surgewin.dll. windows_parts.sh JNI_HEADERS VERSION OUT_FOLDER
set -e
J=$1; V=$2; OUT=$3; N=$(cd "$(dirname "$0")/../native" && pwd); CC=x86_64-w64-mingw32-gcc
SAFE="-s -static-libgcc -Wl,--dynamicbase,--nxcompat,--high-entropy-va"
mkdir -p "$OUT/native"
$CC -O2 -Wall -Wextra -shared -I"$J" -I"$J/win32" "$N/surgewin.c" -o "$N/windows/surgewin.dll" $SAFE \
    -lole32 -luuid -lshell32 -ldwmapi -liphlpapi -lws2_32 -lpowrprof -lgdi32 -ladvapi32 -luser32
x86_64-w64-mingw32-windres -I"$N" -DVERSION_NUMBERS="${V//./,},0" -DVERSION_TEXT="\\\"$V\\\"" "$N/surge.rc" -O coff -o "$OUT/surge.res"
$CC -O2 -Wall -Wextra -municode -mwindows -I"$J" -I"$J/win32" "$N/starter.c" "$OUT/surge.res" -o "$OUT/Surge.exe" $SAFE -Wl,--stack,4194304 -lshell32 -lole32 -luuid -luser32
rm "$OUT/surge.res"
