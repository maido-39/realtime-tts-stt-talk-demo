# 온디바이스 일본어 음성대화 데모

마이크에 일본어로 말하면 휴대폰 안에서 STT → LLM → TTS를 거쳐 음성으로 답합니다.
서버 없이 브라우저만으로 동작하며, 음성과 대화 내용은 기기 밖으로 나가지 않습니다.

| 역할 | 모델 | 크기 | 실행 |
|---|---|---|---|
| STT (기본) | [SenseVoice-Small](https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17) int8 · 한국어·일본어·영어 | 240 MB | WASM |
| STT (일본어 전용) | [chibi-asr-v2](https://github.com/simulacra-inc/chibi-asr-v2) · 말하는 중 표시 | 29 MB | WASM SIMD |
| LLM (기본) | [LFM2.5-1.2B-JP-202606](https://huggingface.co/LiquidAI/LFM2.5-1.2B-JP-202606-ONNX) | 744 MB | **WebGPU** |
| LLM (가벼움) | LFM2.5-350M / chibi-llm | 255 MB / 71 MB | WebGPU / WASM |
| TTS | [Koyori-TTS Nano](https://github.com/yossy79/Koyori-TTS-Nano) / chibi-tts | 1.6 MB / 10 MB | WASM |
| TTS (목소리 복제) | [Irodori-TTS v4.1 MF](https://github.com/Aratako/Irodori-TTS) ([ONNX](https://huggingface.co/ryusei-46/Irodori-TTS-v4.1-ONNX-WebGPU)) | 1.8 GB | **WebGPU** |

## 레퍼런스 음성의 목소리로 말하기

**목소리** 목록에서 "+ 파일로 새 프리셋 만들기"를 고르고 한 사람이 말하는 녹음 파일을 올리면(여러 개 가능) 프리셋이 만들어집니다. 파일마다 "자르기"를 열면 쉬는 곳에서 나눈 구간 목록이 나오고, 구간별로 듣기, 끄기, 시작·끝 0.1초 조정을 할 수 있습니다. 원본 파일은 바뀌지 않습니다. 남긴 길이 합계는 10~30초가 적정이며 앞의 30초까지 씁니다.
프리셋은 이 기기에 저장되고 마지막에 쓴 것이 자동으로 선택됩니다. 대화 중에도 "다른 프리셋으로 바꾸기"로 교체할 수 있고, "그대로 읽기"는 LLM 없이 입력한 문장을 그 목소리로 읽습니다.

- 본인 목소리이거나 본인에게 허락받은 목소리만 사용하세요. 모델 조건이 동의 없는 사칭을 금지합니다.
- 1.8 GB를 받고 GPU 메모리를 많이 씁니다. LLM은 350M처럼 작은 것을 권합니다.
- Koyori처럼 바로 대답하지 않습니다. 휴대폰에서는 문장마다 수 초 이상 예상해야 합니다(실측 전).

## 안드로이드 NPU 앱

Snapdragon 8 Gen 3용 네이티브 앱은 [`android/`](android/)에 있습니다.

## 왜 네이티브 앱이 아니라 웹인가

STT와 TTS가 이미 브라우저용 WASM으로 배포되어 있고([chibi-runtime](https://github.com/simulacra-inc/chibi-runtime)),
LLM은 WebGPU용 ONNX가 공식 제공됩니다. 안드로이드 네이티브는 STT 런타임 이식부터 필요합니다.

## 휴대폰에서 실행 (Galaxy Z Fold 6 등)

1. 저장소 **Settings → Pages → Source**를 **GitHub Actions**로 설정합니다(최초 1회).
2. **Actions → Deploy to GitHub Pages**를 실행합니다(push할 때도 자동 실행).
3. 휴대폰의 최신 Chrome에서 `https://maido-39.github.io/realtime-tts-stt-talk-demo/`를 엽니다.
4. "모델 불러오기" → "대화 시작". 첫 다운로드는 와이파이를 권장합니다.

화면 위에 `WebGPU, q4f16`이 보이면 GPU 가속이 켜진 것입니다.
WebGPU가 없는 브라우저에서는 LFM2.5와 Irodori를 고를 수 없고, chibi-llm을 씁니다.

### PC에서 실행하고 cloudflared로 휴대폰에 연결

```sh
npm ci
npm run build && npm run preview          # http://localhost:4173
cloudflared tunnel --url http://localhost:4173
```

마이크는 HTTPS(또는 localhost)에서만 열리므로 `http://192.168.x.x` 주소로는 쓸 수 없습니다.

## 지연을 줄이는 구조

- 말하는 동안 STT가 0.32초 단위로 받아씁니다.
- LLM 답을 문장(첫 조각은 쉼표) 단위로 잘라, LLM이 생성하는 동안 TTS가 병행 합성합니다.
- 각 엔진은 별도 Web Worker에서 실행됩니다.
- 화면에 단계별 지연(침묵 판정, STT, LLM 첫 토큰, TTS, 말끝→첫 소리)이 표시됩니다.

## 다른 프로젝트에서 모듈 쓰기

`src/kit/`은 UI와 분리되어 있습니다. 필요한 폴더와 `core/`를 복사해서 쓰면 됩니다.

```
src/kit/
  core/      SttEngine · LlmEngine · TtsEngine 인터페이스, Worker RPC
  stt/       ChibiStt
  llm/       TransformersLlm (WebGPU), ChibiLlm
  tts/       KoyoriTts, ChibiTts, IrodoriTts (irodori/core.ts는 Node에서도 동작)
  audio/     Mic, EnergyVad, Player
  pipeline/  Conversation, SentenceChunker
```

번들러는 Worker와 `new URL(..., import.meta.url)`을 처리해야 합니다(Vite에서 확인).

```ts
// STT만
const stt = new ChibiStt();
await stt.load();
const session = stt.start({ words: ["逆瀬川"], fillers: false });
session.onPartial = console.log;
new Mic().start((frame) => session.push(frame));   // 끝나면 await session.finish()

// TTS만 (koyori-core.js를 서빙하는 주소와 파일 크기)
const tts = new KoyoriTts(coreUrl, coreBytes);
const player = new Player();
await player.unlock();                              // 클릭 이벤트 안에서
await tts.load();
player.play(await tts.synthesize("こんにちは"));

// LLM만 (ortBase: public/vendor/ort/ 를 서빙하는 주소)
const llm = new TransformersLlm({ model, revision, files, ortBase, ortSizes });   // 값은 src/app/main.ts 참고
await llm.load();
await llm.generate([{ role: "user", content: "こんにちは" }], { onToken: console.log });
```

새 모델은 `core/types.ts`의 인터페이스를 구현하면 `Conversation`에 그대로 꽂을 수 있습니다.

## 다운로드와 파일 받아쓰기

- 모델은 `core/assets.ts` 하나가 8MB 조각으로 받아 저장합니다. 끊기면 재시도하고, 취소하거나 새로고침해도 받은 조각부터 이어갑니다.
- "녹음 파일 받아쓰기"에 음성 파일을 넣으면 글로 바꿉니다(`transcribeFile`).
- "기록 복사"는 브라우저·모델·턴별 지연을 클립보드에 담습니다. 아무 데도 전송하지 않습니다.

## 검증한 범위

리눅스 컨테이너(4코어, GPU 없음)의 Chromium과 Firefox 162에서 확인했습니다.

- Firefox: 다운로드, 마이크(가상 장치에 합성 음성), 대답, 재생, 파일 받아쓰기, 기록 복사
- Chromium: 다운로드 강제 끊기 후 재시도, 취소·새로고침 후 이어받기, LFM2.5-350M(소프트웨어 WebGPU)
- 말끝→첫 소리: chibi-llm + Koyori 약 0.8–1.5초(침묵 판정 0.6초 포함)

Irodori는 Node(CPU)와 Chromium(소프트웨어 WebGPU)에서 생성한 음성을 chibi-asr-v2로 받아써 원문과 일치하는 것을 확인했습니다.
목소리가 레퍼런스와 얼마나 닮았는지는 합성 음성을 레퍼런스로 썼기 때문에 평가하지 않았습니다.
Node 확인: `node test/irodori.e2e.mjs <모델 폴더> <레퍼런스.wav> <출력 폴더>`

**확인하지 못한 것:** 실제 휴대폰(Firefox Android 포함)의 속도·메모리·발열, `q4f16` WebGPU 경로, 실제 사람 목소리의 인식률, 스피커 에코.

## 라이선스

- chibi-asr-v2, chibi-runtime: Apache-2.0
- SenseVoice: [FunASR Model Open Source License](https://github.com/modelscope/FunASR/blob/main/MODEL_LICENSE)
- LFM2.5: [LFM Open License v1.0](https://huggingface.co/LiquidAI/LFM2.5-1.2B-JP-202606-ONNX/blob/main/LICENSE) — 연 매출 1,000만 달러 이상 조직의 상업 이용은 허용되지 않습니다.
- Irodori-TTS: 코드·모델 MIT. 타인의 목소리를 동의 없이 복제·사칭하거나 허위 정보를 만드는 사용은 금지됩니다.
- Koyori-TTS Nano: 모델·음성은 Apache-2.0이 아닌 [별도 조건](public/vendor/koyori/licenses.html)(Koyori Model License 2.0 / Voice Terms 1.0)입니다.
  `public/vendor/koyori/`는 upstream 브라우저 빌드(커밋 `0566ff1`)에서 가져온 것입니다.
  생성 음성을 재사용 소재로 배포하면 안 됩니다.
