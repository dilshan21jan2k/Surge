# libtorrent4j calls back into Java from native code through SWIG; keep it intact.
-keep class org.libtorrent4j.** { *; }
-dontwarn org.libtorrent4j.**

# Surge's source is open, and its problem reports are read by people: names and line numbers stay as they are.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable
