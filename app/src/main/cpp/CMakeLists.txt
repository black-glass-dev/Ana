cmake_minimum_required(VERSION 3.22.1)
project(unanamorphic)

# ── LibRaw (vendored, LGPL/CDDL dual-licensed) — PC-grade RAW decoding ──────
file(GLOB_RECURSE LIBRAW_SOURCES CONFIGURE_DEPENDS libraw/src/*.cpp)
add_library(libraw_static STATIC ${LIBRAW_SOURCES})
target_include_directories(libraw_static PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/libraw)
target_compile_definitions(libraw_static PRIVATE LIBRAW_LIBRARY_BUILD)
# The app module builds with -fno-exceptions/-fno-rtti; LibRaw requires
# exceptions, so re-enable them for this target only.
target_compile_options(libraw_static PRIVATE -O2 -fno-math-errno -fexceptions -frtti)
target_compile_features(libraw_static PUBLIC cxx_std_17)

# Platform-independent C++17 core (also compiled & tested on the host in CI).
add_library(unanamorphic_core STATIC
    core/params_core.cpp
    core/cpu_filter.cpp
    core/studio_filter.cpp
    core/raw_decoder.cpp)
target_include_directories(unanamorphic_core PUBLIC ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_features(unanamorphic_core PUBLIC cxx_std_17)
# raw_decoder.cpp (LibRaw wrapper) uses try/catch — needs exceptions even
# though the app module globally builds with -fno-exceptions.
target_compile_options(unanamorphic_core PRIVATE -fexceptions -frtti)
target_link_libraries(unanamorphic_core PUBLIC libraw_static)

# Android shared library loaded by NativeBridge.kt.
add_library(unanamorphic SHARED jni_bridge.cpp)
target_link_libraries(unanamorphic unanamorphic_core log)
target_compile_features(unanamorphic PRIVATE cxx_std_17)
