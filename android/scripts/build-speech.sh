#!/bin/sh
# Builds speech.cpp (the Irodori-TTS v5 runtime) and the app's JNI library for arm64, with the Vulkan backend.
# Needs the Android NDK (ANDROID_NDK), cmake and ninja. With HOST_ONLY=1 it builds for this PC, for the unit tests.
set -eu
root=$(cd "$(dirname "$0")/.." && pwd)
work=${SPEECH_BUILD:-$root/build/speech}
mkdir -p "$work"
fetch() { # directory repository commit
    [ -d "$work/$1/.git" ] || git clone -q "$2" "$work/$1"
    git -C "$work/$1" checkout -q "$3"
}
fetch speech.cpp https://github.com/nyosegawa/speech.cpp 438ef299b01cb8637c0aa6447a09e2af0ebaf81f
git -C "$work/speech.cpp" submodule update -q --init
src=$work/speech.cpp

if [ -n "${HOST_ONLY:-}" ]; then
    cmake -S "$src" -B "$work/host" -G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_PLATFORM_NO_VERSIONED_SONAME=ON >/dev/null
    ninja -C "$work/host" libspeech.so
    g++ -O2 -shared -fPIC -std=c++17 -I"$src/include" -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
        "$root/speech/speech_jni.cpp" -L"$work/host" -lspeech -Wl,-rpath,"$work/host" -o "$work/host/libspeechjni.so"
    exit 0
fi

fetch vulkan-headers https://github.com/KhronosGroup/Vulkan-Headers b32b336a4e540ca06c830c48deee337b6f5bca20
fetch spirv-headers https://github.com/KhronosGroup/SPIRV-Headers ce4f29cd5a7b810166292fcf2bb0f7fb9918c60e
cmake -S "$work/spirv-headers" -B "$work/spirv-headers/b" -DCMAKE_INSTALL_PREFIX="$work/spirv" >/dev/null
cmake --install "$work/spirv-headers/b" >/dev/null

tools=$ANDROID_NDK/toolchains/llvm/prebuilt/linux-x86_64
cmake -S "$src" -B "$work/arm64" -G Ninja -DCMAKE_BUILD_TYPE=Release -DCMAKE_PLATFORM_NO_VERSIONED_SONAME=ON \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a \
    -DANDROID_PLATFORM=android-31 -DANDROID_STL=c++_static \
    -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+i8mm+fp16 \
    -DGGML_VULKAN=ON -DVulkan_GLSLC_EXECUTABLE="$ANDROID_NDK/shader-tools/linux-x86_64/glslc" \
    -DVulkan_INCLUDE_DIR="$work/vulkan-headers/include" \
    -DVulkan_LIBRARY="$tools/sysroot/usr/lib/aarch64-linux-android/31/libvulkan.so" \
    -DSPIRV-Headers_DIR="$work/spirv/share/cmake/SPIRV-Headers" \
    -DCMAKE_CXX_FLAGS="-isystem $work/spirv/include -isystem $work/vulkan-headers/include" >/dev/null
ninja -C "$work/arm64" libspeech.so

out=$root/kit/src/main/jniLibs/arm64-v8a
mkdir -p "$out"
"$tools/bin/llvm-strip" --strip-unneeded -o "$out/libspeech.so" "$work/arm64/libspeech.so"
"$tools/bin/aarch64-linux-android31-clang++" -O2 -shared -fPIC -std=c++17 -static-libstdc++ -I"$src/include" \
    "$root/speech/speech_jni.cpp" -L"$out" -lspeech -Wl,-z,max-page-size=16384 -o "$out/libspeechjni.so"
"$tools/bin/llvm-strip" --strip-unneeded "$out/libspeechjni.so"
