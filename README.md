# 온디바이스 일본어 음성대화 데모

마이크에 일본어로 말하면 휴대폰 안에서 STT → LLM → TTS를 거쳐 음성으로 답합니다.
서버 없이 브라우저만으로 동작하며, 음성과 대화 내용은 기기 밖으로 나가지 않습니다.

| 역할 | 모델 | 크기 | 실행 |
|---|---|---|---|
| STT | [chibi-asr-v2](https://github.com/simulacra-inc/chibi-asr-v2) | 29 MB | WASM SIMD |
| LLM (기본) | [LFM2.5-1.2B-JP-202606](https://huggingface.co/LiquidAI/LFM2.5-1.2B-JP-202606-ONNX) | 744 MB | **WebGPU** |
| LLM (가벼움) | LFM2.5-350M / chibi-llm | 255 MB / 71 MB | WebGPU / WASM |
| TTS | [Koyori-TTS Nano](https://github.com/yossy79/Koyori-TTS-Nano) / chibi-tts | 1.6 MB / 10 MB | WASM |

## 왜 네이티브 앱이 아니라 웹인가

STT와 TTS가 이미 브라우저용 WASM으로 배포되어 있고([chibi-runtime](https://github.com/simulacra-inc/chibi-runtime)),
LLM은 WebGPU용 ONNX가 공식 제공됩니다. 안드로이드 네이티브는 STT 런타임 이식부터 필요합니다.

## 휴대폰에서 실행 (Galaxy Z Fold 6 등)

1. 저장소 **Settings → Pages → Source**를 **GitHub Actions**로 설정합니다(최초 1회).
2. **Actions → Deploy to GitHub Pages**를 실행합니다(push할 때도 자동 실행).
3. 휴대폰의 최신 Chrome에서 `https://maido-39.github.io/realtime-tts-stt-talk-demo/`를 엽니다.
4. "모델 불러오기" → "대화 시작". 첫 다운로드는 와이파이를 권장합니다.

화면 위에 `WebGPU, q4f16`이 보이면 GPU 가속이 켜진 것입니다.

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
  tts/       KoyoriTts, ChibiTts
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

// TTS만 (coreUrl: public/vendor/koyori/koyori-core.js 를 서빙하는 주소)
const tts = new KoyoriTts(coreUrl);
const player = new Player();
await player.unlock();                              // 클릭 이벤트 안에서
await tts.load();
player.play(await tts.synthesize("こんにちは"));

// LLM만 (ortBase: public/vendor/ort/ 를 서빙하는 주소)
const llm = new TransformersLlm({ model: "LiquidAI/LFM2.5-1.2B-JP-202606-ONNX", ortBase });
await llm.load();
await llm.generate([{ role: "user", content: "こんにちは" }], { onToken: console.log });
```

새 모델은 `core/types.ts`의 인터페이스를 구현하면 `Conversation`에 그대로 꽂을 수 있습니다.

## 검증한 범위

리눅스의 헤드리스 Chromium에 합성 음성을 가짜 마이크로 넣어 확인했습니다(4코어, GPU 없음).

- STT → chibi-llm → Koyori: 말끝→첫 소리 약 1.5–1.6초(침묵 판정 0.6초 포함)
- LFM2.5-350M: 소프트웨어 WebGPU에서 답변까지 동작(속도는 의미 없음)
- LFM2.5-1.2B: 브라우저에서 로드 성공, 답변은 소프트웨어 GPU가 너무 느려 5분 안에 못 받음. q4f16 가중치는 Node CPU에서 정상 답변 확인

**확인하지 못한 것:** 실제 휴대폰의 속도·메모리·발열, `q4f16` WebGPU 경로, 실제 사람 목소리의 인식률,
스피커 사용 시 에코(그래서 "말 끊기"는 기본 꺼짐).

## 라이선스

- chibi-asr-v2, chibi-runtime: Apache-2.0
- LFM2.5: [LFM Open License v1.0](https://huggingface.co/LiquidAI/LFM2.5-1.2B-JP-202606-ONNX/blob/main/LICENSE) — 연 매출 1,000만 달러 이상 조직의 상업 이용은 허용되지 않습니다.
- Koyori-TTS Nano: 모델·음성은 Apache-2.0이 아닌 [별도 조건](public/vendor/koyori/licenses.html)(Koyori Model License 2.0 / Voice Terms 1.0)입니다.
  `public/vendor/koyori/`는 upstream 브라우저 빌드(커밋 `0566ff1`)에서 가져온 것입니다.
  생성 음성을 재사용 소재로 배포하면 안 됩니다.
