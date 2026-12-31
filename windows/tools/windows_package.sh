#!/bin/bash
# Makes SurgeSetup-VERSION.exe out of its parts, on Linux.
#   JDK=Windows Java 21 (folder with jmods)  VC=folder with msvcp140.dll and vcruntime140*.dll
#   PYTHON=unpacked nuget "python" package (its tools folder)  QJS=qjs.exe  JARS=folder made by "gradle collect -Pwindows"  WORK=folder for the results
#   WINDOWS=a command that runs a Windows program, for example wine: it makes the file that lets Surge open quickly. Without it Surge only opens slower.
#       What goes into that file is in tools/classes.txt. New list after bigger changes: start Surge.exe with
#       SURGE_JAVA=-XX:DumpLoadedClassList=C:\classes.txt in the environment, open every screen once, and shut it down.
set -e
H=$(cd "$(dirname "$0")/.." && pwd); V=$(sed -n 's/^version = "\(.*\)"/\1/p' "$H/build.gradle.kts"); D=$WORK/Surge
rm -rf "$D"; mkdir -p "$D"
# Java: only the parts Surge uses.
jlink --module-path "$JDK/jmods" --add-modules java.base,java.desktop,java.logging,java.net.http,java.xml,java.instrument,jdk.unsupported,jdk.crypto.ec,jdk.crypto.mscapi,jdk.localedata,jdk.accessibility \
    --strip-debug --no-header-files --no-man-pages --output "$D/runtime"
mkdir -p "$WORK/parts"; mv "$D/runtime/bin/java.exe" "$WORK/parts/"; rm -f "$D"/runtime/bin/*.exe
for f in msvcp140 vcruntime140 vcruntime140_1; do cp "$(find "$VC" -iname "$f.dll" | head -1)" "$D/runtime/bin/$f.dll"; done
# Surge and its libraries. The part that paints lies next to them instead of unpacking itself at the first start.
cp -r "$JARS" "$D/app"; python3 -I "$H/tools/fewer_icons.py" "$D/app"
"$H/tools/windows_parts.sh" "$JDK/include" "$V" "$D"
cp "$H"/native/windows/*.dll "$D/native/"
S=$(ls "$D"/app/*skiko-awt-runtime*.jar); unzip -q -o "$S" skiko-windows-x64.dll icudtl.dat -d "$D/native"; rm "$S"
# Python and QuickJS, for yt-dlp.
mkdir -p "$D/tools/python"; cp -r "$PYTHON"/{DLLs,Lib,LICENSE.txt,python.exe,python3.dll,python3??.dll,vcruntime140.dll,vcruntime140_1.dll} "$D/tools/python/"
(cd "$D/tools/python"; rm -rf Lib/{tkinter,idlelib,turtledemo,ensurepip,test,pydoc_data,lib2to3,site-packages,venv,turtle.py,unittest,curses,dbm} DLLs/{winsound.pyd,python.cat}; find . -name __pycache__ -type d -prune -exec rm -r {} +)
cp "$QJS" "$D/tools/qjs.exe"
# The installer only keeps even seconds, and the file for a quick start looks at the dates.
find "$D" -type f -exec touch -d "@$(($(date +%s) / 2 * 2))" {} +
# The file for a quick start. It only fits these jars, with these dates, in this order; Surge.exe sorts them the same way.
if [ -n "$WINDOWS" ] && [ -f "$H/tools/classes.txt" ]; then
  cp "$WORK/parts/java.exe" "$D/runtime/bin/"; cp "$H/tools/classes.txt" "$WORK/parts/"
  (cd "$D"; P=$(cd app; ls *.jar | LC_ALL=C sort | sed 's|^|app\\|' | paste -sd';')
   $WINDOWS runtime/bin/java.exe -Xshare:dump -XX:+UseG1GC -Xmx1g "-XX:SharedClassListFile=$(realpath --relative-to=. "$WORK/parts/classes.txt" | tr / '\\')" '-XX:SharedArchiveFile=runtime\bin\server\surge.jsa' -cp "$P" > "$WORK/parts/quick.log" 2>&1 || true)
  rm "$D/runtime/bin/java.exe"; ls -la "$D/runtime/bin/server"
  [ -f "$D/runtime/bin/server/surge.jsa" ] || { echo "No quick start:"; tail -5 "$WORK/parts/quick.log"; exit 1; }
fi
find "$D" -type f -exec chmod 644 {} +
du -sh "$D" "$D"/*
[ "$SETUP" = no ] && exit # only the folder
makensis -V2 -DVERSION="$V" -DFROM="$D" -DOUT="$WORK/SurgeSetup-$V.exe" -DICON="$H/native/surge.ico" -DSIDE="$H/native/side.bmp" "$H/tools/setup.nsi"
ls -la "$WORK/SurgeSetup-$V.exe"
