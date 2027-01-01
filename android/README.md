# 안드로이드 NPU 앱

웹 데모의 네이티브 판입니다. Galaxy Z Fold6 등 **Snapdragon 8 Gen 3 (SM8650)** 전용으로 만들었습니다.
**실제 기기에서 실행해 본 적은 아직 없습니다.**

| 단계 | 모델 | 실행 | 크기 |
|---|---|---|---|
| VAD | Silero | CPU | 앱에 포함 |
| STT | SenseVoice (sherpa-onnx, QNN) | **NPU** | 162 MB |
| LLM | Gemma 4 E2B — [커뮤니티 SM8650 빌드](https://huggingface.co/dfkozlov/gemma-4-E2B-it-litert-lm) | **NPU** | 2.6 GB |
| LLM (선택) | Gemma 4 E4B — [커뮤니티 SM8650 빌드](https://huggingface.co/OliverUlm/gemma-4-E4B-it-qat-sm8650-litertlm) | **NPU** | 3.4 GB |
| LLM (선택) | LFM2.5-1.2B-JP (LiteRT-LM) | CPU | 1.2 GB |
| TTS | Koyori-TTS Nano (WebView 안의 WASM) | CPU | 앱에 포함 |

- 런타임은 LiteRT-LM 0.21.0 · LiteRT Qualcomm 2.5.0 · QNN 2.53.0입니다. E2B 빌드의 제작자는 0.18.1에서 확인했으므로, E2B가 초기화에 실패하면 E4B를 써 보세요.
- LFM2.5는 LiteRT-LM 0.19.0 이상이 필요합니다(PC에서 0.21.0으로 대답 확인).
- LFM2.5-1.2B-JP는 공식 NPU 빌드가 SM8850용뿐이라 NPU로 돌릴 수 없습니다.
- 한국어·일본어·영어·중국어를 자동으로 가려 인식합니다. 대답은 일본어 음성입니다.
- TTS는 NPU용 일본어 빌드를 찾지 못해 CPU입니다. 
- 말하는 동안과 대답하는 동안에는 마이크를 무시합니다(끼어들기는 "끊기" 버튼).
- 한 번에 알아듣는 길이는 최대 9초입니다. 대화는 8턴마다 새로 시작합니다.

## 구조

- `kit/` — 재사용 모듈: `SttEngine` · `LlmEngine` · `TtsEngine`, `Conversation`, `Downloader`
- `app/` — 화면 하나

## 빌드

JDK 21, Gradle 8.14, Android SDK 36이 필요합니다.

```sh
scripts/fetch-native.sh        # QNN을 켠 sherpa-onnx 라이브러리와 VAD 모델
gradle :app:assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
gradle :kit:testDebugUnitTest
```

## 설치

APK를 휴대폰으로 옮겨 열고 "출처를 알 수 없는 앱" 설치를 허용합니다. 첫 실행에서 모델을 내려받습니다(와이파이 권장).
문제가 생기면 "기록 복사" 내용이나 화면의 오류 문구가 필요합니다.

## 라이선스

sherpa-onnx Apache-2.0 · SenseVoice는 [FunASR 모델 라이선스](https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE) ·
LiteRT-LM Apache-2.0 · Qualcomm QNN 런타임은 Qualcomm 라이선스 · Gemma 4 Apache-2.0 · LFM Open License v1.0 ·
Koyori 이용 조건은 `public/vendor/koyori/licenses.html`.

## 목소리 프리셋 (Irodori)

한 사람의 녹음 파일 여러 개를 골라 이름을 붙이면 프리셋으로 저장됩니다. 처음 불러올 때 한 번 분석해 두고
(파일 순서대로 이어 붙여 앞의 30초, 공식 구현과 같은 방식), 다음부터는 마지막에 고른 프리셋이 자동으로 선택됩니다.
목록에는 내장 Koyori와 프리셋이 함께 나옵니다.

- 모델 1.53 GB를 추가로 받습니다: [int8 포트](https://huggingface.co/Ryoppi/Irodori-TTS-v4.1-Small-MF-ONNX-int8)와
  [레퍼런스 인코더](https://huggingface.co/ryusei-46/Irodori-TTS-v4.1-ONNX-WebGPU). 실행은 CPU(ONNX Runtime 1.17.1)입니다.
- 파일마다 "자르기": 파형을 끌거나, 받아쓴 글자 묶음을 눌러 쓸 부분만 남깁니다. 원본은 바뀌지 않습니다. 글자 표시는 NPU 인식 모델(162 MB)이 필요하고, 남긴 길이 합계는 10~30초가 적정입니다.
- 본인 목소리이거나 허락받은 목소리만 사용하세요.
- 앱 안에서의 **학습**(chibi-tts `add-voice` 같은)은 없습니다. 프리셋은 학습 없이 레퍼런스를 따라 하는 방식입니다.
- PC에서 실제 모델로 확인: `IRODORI_DIR=… IRODORI_REFS=a.wav:b.wav IRODORI_OUT=… gradle :kit:testDebugUnitTest`
