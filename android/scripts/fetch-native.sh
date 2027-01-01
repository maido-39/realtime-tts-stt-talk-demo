#!/bin/sh
# Takes the QNN-enabled sherpa-onnx libraries and the Silero VAD model out of the sherpa-onnx project's
# own QNN APK (the libraries published on Maven and GitHub are built without QNN).
set -eu
cd "$(dirname "$0")/../kit/src/main"
APK=${SHERPA_APK:-$(mktemp -d)/sherpa-qnn.apk}
[ -f "$APK" ] || curl -fL -o "$APK" "https://huggingface.co/csukuangfj/sherpa-onnx-apk/resolve/main/qnn-vad-asr-simulated-streaming/1.12.22/sherpa-onnx-1.12.22-qnn-arm64-v8a-simulated_streaming_asr-zh_en_ko_ja_yue-5-seconds-sense_voice_2024_07_17_int8.apk"
echo "9f8f43f58fa115d27166bd8f49212451cf257fddda82d0bd3207be980fb5a6fa  $APK" | sha256sum -c -
mkdir -p jniLibs/arm64-v8a
# libonnxruntime.so comes from the onnxruntime-android dependency (the same 1.17.1).
unzip -o -j "$APK" lib/arm64-v8a/libsherpa-onnx-jni.so -d jniLibs/arm64-v8a
# libonnxruntime.so comes from the onnxruntime-android dependency (the same 1.17.1).
unzip -o -j "$APK" assets/silero_vad.onnx -d assets
