cmake_minimum_required(VERSION 3.22.1)
project(unanamorphic)

# Platform-independent C++17 core (also compiled & tested on the host in CI).
add_library(unanamorphic_core STATIC
    core/params_core.cpp
    core/cpu_filter.cpp)
target_include_directories(unanamorphic_core PUBLIC ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_features(unanamorphic_core PUBLIC cxx_std_17)

# Android shared library loaded by NativeBridge.kt.
add_library(unanamorphic SHARED jni_bridge.cpp)
target_link_libraries(unanamorphic unanamorphic_core log)
target_compile_features(unanamorphic PRIVATE cxx_std_17)
