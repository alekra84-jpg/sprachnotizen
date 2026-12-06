# Native Spracherkennung: whisper.cpp (Git-Submodul) + schlanke JNI-Schicht.
cmake_minimum_required(VERSION 3.22)
project(sprachnotizen_whisper C CXX)

# Immer optimiert bauen, auch im Debug-Build der App (sonst ist Whisper um ein Vielfaches langsamer)
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)
set(CMAKE_C_FLAGS_RELEASE   "-O3 -DNDEBUG")
set(CMAKE_CXX_FLAGS_RELEASE "-O3 -DNDEBUG")

set(BUILD_SHARED_LIBS      OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
set(WHISPER_ALL_WARNINGS   OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE            OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP            OFF CACHE BOOL "" FORCE)   # eigener Thread-Pool von ggml genügt
# ARMv8.2 mit Dot-Product und FP16: Snapdragon 730G (Kryo 470) und neuer, Pixel 8 Pro
set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)

add_subdirectory(whisper.cpp)

add_library(whisper_jni SHARED whisper_jni.cpp)
target_link_libraries(whisper_jni PRIVATE whisper log)
target_link_options(whisper_jni PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)
