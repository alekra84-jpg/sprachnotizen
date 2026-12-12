# Native Spracherkennung: whisper.cpp (Git-Submodul) + schlanke JNI-Schicht.
cmake_minimum_required(VERSION 3.22)
project(sprachnotizen_whisper C CXX)

# Immer optimiert bauen, auch im Debug-Build der App (sonst ist Whisper um ein Vielfaches langsamer)
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)
set(CMAKE_C_FLAGS_RELEASE   "-O3 -DNDEBUG")
set(CMAKE_CXX_FLAGS_RELEASE "-O3 -DNDEBUG")

# Mehrere CPU-Varianten von ggml als eigene .so; zur Laufzeit wird die beste geladen (0.7.2).
# Vorher fest ARMv8.2+dotprod+fp16 -> SIGILL auf älteren Kernen (Cortex-A53, Galaxy XCover 4s).
set(BUILD_SHARED_LIBS      ON  CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL        ON  CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS  ON  CACHE BOOL "" FORCE)
set(GGML_CPU_ARM_ARCH      ""  CACHE STRING "" FORCE)   # alter Cache-Wert stört ALL_VARIANTS
set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -Wl,-z,max-page-size=16384")
set(WHISPER_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
set(WHISPER_ALL_WARNINGS   OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE            OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP            OFF CACHE BOOL "" FORCE)   # eigener Thread-Pool von ggml genügt

add_subdirectory(whisper.cpp)

add_library(whisper_jni SHARED whisper_jni.cpp)
target_link_libraries(whisper_jni PRIVATE whisper ggml log)
target_link_options(whisper_jni PRIVATE -Wl,--gc-sections)
