cmake_minimum_required(VERSION 3.22.1)
project(abbottbridge LANGUAGES CXX)

# Research-only native bridge to Abbott's libDataProcessing.so (extracted at
# runtime from the installed LibreLink APK; never bundled — see
# docs/PROTOCOL_RESEARCH.md "Provenance log" and KNOWN_LIMITATIONS.md).

add_library(abbottbridge SHARED
    abbott_jni_substitute.cpp
    abbott_bridge.cpp)

target_compile_features(abbottbridge PRIVATE cxx_std_17)
target_compile_options(abbottbridge PRIVATE -Wall -Wno-unused-parameter)

# liblog for __android_log_print, libdl for dlopen/dlsym.
target_link_libraries(abbottbridge PRIVATE log dl)
