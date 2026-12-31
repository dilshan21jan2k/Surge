# Used by tools/torrent_library.sh: libtorrent and the bridge to Java in one library.
cmake_minimum_required(VERSION 3.22)
project(torrent4j C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)

# What libtorrent's own build would search for.
set(CMAKE_FIND_ROOT_PATH_MODE_PACKAGE BOTH)
set(OPENSSL_ROOT_DIR "${SSL}" CACHE PATH "" FORCE)
set(OPENSSL_INCLUDE_DIR "${SSL}/include" CACHE PATH "" FORCE)
set(OPENSSL_CRYPTO_LIBRARY "${SSL}/lib/libcrypto.a" CACHE FILEPATH "" FORCE)
set(OPENSSL_SSL_LIBRARY "${SSL}/lib/libssl.a" CACHE FILEPATH "" FORCE)
set(OPENSSL_USE_STATIC_LIBS ON)
set(Boost_INCLUDE_DIR "${BOOST}" CACHE PATH "" FORCE)

# The same choices as libtorrent4j's own build, except for "webtorrent" (peers in web browsers): it brings three more
# network libraries and their threads along.
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(deprecated-functions OFF CACHE BOOL "" FORCE)
set(webtorrent OFF CACHE BOOL "" FORCE)
set(logging ON CACHE BOOL "" FORCE)
# Line numbers for reading crash reports; they stay out of the app (see the script).
if (ANDROID)
    add_compile_options(-gline-tables-only)
endif()
add_compile_options(-fno-strict-aliasing -fstack-protector-strong -ffunction-sections -fdata-sections)
include_directories(SYSTEM "${BOOST}")
add_subdirectory("${LIBTORRENT}" libtorrent EXCLUDE_FROM_ALL)
target_compile_options(torrent-rasterbar PRIVATE -w)

add_library(torrent4j SHARED "${BRIDGE}")
target_include_directories(torrent4j PRIVATE "${BRIDGE_INCLUDE}" ${JNI})
target_compile_options(torrent4j PRIVATE -w)
target_link_libraries(torrent4j PRIVATE torrent-rasterbar "${SSL}/lib/libssl.a" "${SSL}/lib/libcrypto.a")
if (WIN32)
    # Nothing but Windows itself is needed to run it: the compiler's own libraries go in too.
    set_target_properties(torrent4j PROPERTIES PREFIX "lib")
    target_link_options(torrent4j PRIVATE -static -Wl,--gc-sections -Wl,--build-id)
    target_link_libraries(torrent4j PRIVATE ws2_32 crypt32 bcrypt gdi32 user32 advapi32 iphlpapi mswsock)
else()
    target_link_options(torrent4j PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,--build-id=sha1 -Wl,-z,max-page-size=16384)
endif()
if (ANDROID)
    target_link_libraries(torrent4j PRIVATE log)
endif()
