// Speaks in the voice of a reference recording (Irodori-TTS v4.1 Small-MF, MIT). About 1.8 GB and WebGPU.
// Only use a voice you have the right to use: the model's terms forbid cloning people without consent.
import { keptParts, type VoiceFile } from "../../audio/voiceSets.ts";
import { applyKeep, MAX_REFERENCE_SECONDS } from "../../audio/trim.ts";
import { download, type Asset } from "../../core/assets.ts";
import { WorkerClient } from "../../core/rpc.ts";
import type { OnStatus, OnStep, Speech, TtsEngine } from "../../core/types.ts";

const BASE =
  "https://huggingface.co/ryusei-46/Irodori-TTS-v4.1-ONNX-WebGPU/resolve/8259696dc5e4a408b4aed2e9f8e08f69d2e7af33/";

const FILES: Record<string, number> = {
  "shared/encoder.onnx": 8246664,
  "shared/encoder.onnx.data": 636050944,
  "shared/duration.onnx": 257221,
  "shared/duration.onnx.data": 43567616,
  "dit-meanflow/dit.onnx": 2734667,
  "dit-meanflow/dit.onnx.data": 745886720,
  "shared/decoder.onnx": 839817,
  "shared/decoder.onnx.data": 166135616,
  "shared/dac_encoder.onnx": 940694,
  "shared/dac_encoder.onnx.data": 54697984,
  "shared/speaker.onnx": 1362734,
  "shared/speaker.onnx.data": 121015296,
  "tokenizer/tokenizer_text.json": 3228566,
  "tokenizer/tokenizer_config.json": 668,
  "tokenizer/forced_splits.json": 1800,
};

/** Longest file that is read; only the kept 30 seconds are used. */
const MAX_FILE_SECONDS = 600;

export type EncodedVoice = { state: Float32Array; length: number };

export interface IrodoriConfig {
  /** Where ort-wasm-simd-threaded.asyncify.{mjs,wasm} are served, and their sizes. */
  ortBase: string;
  ortSizes: { mjs: number; wasm: number };
  /** "wasm" only for testing; the models barely fit in WebAssembly memory. */
  ep?: "webgpu" | "wasm";
}

/** Any audio file the browser decodes -> 48 kHz mono, at most ten minutes. */
export async function decode48k(file: Blob): Promise<Float32Array> {
  const context = new AudioContext();
  let decoded: AudioBuffer;
  try {
    decoded = await context.decodeAudioData(await file.arrayBuffer());
  } catch {
    throw new Error("레퍼런스 파일을 읽지 못했습니다. wav, mp3, m4a를 써 보세요.");
  } finally {
    void context.close();
  }
  const seconds = Math.min(MAX_FILE_SECONDS, decoded.duration);
  const offline = new OfflineAudioContext(1, Math.max(1, Math.floor(seconds * 48000)), 48000);
  const source = offline.createBufferSource();
  source.buffer = decoded;
  source.connect(offline.destination);
  source.start();
  return (await offline.startRendering()).getChannelData(0);
}

export class IrodoriTts implements TtsEngine {
  private client?: WorkerClient;
  private config: IrodoriConfig;

  constructor(config: IrodoriConfig) {
    this.config = config;
  }

  assets(): Asset[] {
    const { ortBase, ortSizes } = this.config;
    return [
      ...(["mjs", "wasm"] as const).map((kind) => ({
        name: `ONNX Runtime .${kind}`,
        url: `${ortBase}ort-wasm-simd-threaded.asyncify.${kind}`,
        size: ortSizes[kind],
      })),
      ...Object.entries(FILES).map(([path, size]) => ({ name: path.split("/").pop()!, url: BASE + path, size })),
    ];
  }

  async load(onStatus?: OnStatus) {
    await download(this.assets());
    this.client = new WorkerClient(new Worker(new URL("./irodori.worker.ts", import.meta.url), { type: "module" }));
    const { ortBase, ep = "webgpu" } = this.config;
    await this.client.call(
      "load",
      { assets: this.assets(), ortBase, ep },
      { onEvent: (_, note) => onStatus?.(note) },
    );
  }

  /**
   * The voice to speak in: one or more recordings of one speaker, 30 seconds in total are used.
   * Call after load, and again to change it.
   */
  async setReference(files: VoiceFile[], onStatus?: OnStatus): Promise<EncodedVoice> {
    if (!this.client) throw new Error("TTS is not loaded");
    const recordings: Float32Array[] = [];
    let seconds = 0;
    for (const file of files) {
      if (seconds >= MAX_REFERENCE_SECONDS) break;
      onStatus?.(`파일 읽는 중 ${recordings.length + 1}/${files.length}`);
      let audio = applyKeep(await decode48k(file.blob), 48000, keptParts(file));
      audio = audio.slice(0, Math.max(0, Math.round((MAX_REFERENCE_SECONDS - seconds) * 48000)));
      seconds += audio.length / 48000;
      recordings.push(audio);
    }
    if (seconds < 1) throw new Error("레퍼런스 음성은 모두 합쳐 1초 이상이어야 합니다.");
    return this.client.call<EncodedVoice>("reference", { recordings }, {
      onEvent: (_, note) => onStatus?.(note),
      transfer: recordings.map((r) => r.buffer),
    });
  }

  /** A voice that [setReference] returned earlier, without analysing the files again. */
  async useVoice(voice: EncodedVoice) {
    if (!this.client) throw new Error("TTS is not loaded");
    await this.client.call("useVoice", { voice });
  }

  synthesize(text: string, onStep?: OnStep): Promise<Speech> {
    if (!this.client) throw new Error("TTS is not loaded");
    return this.client.call<Speech>("synthesize", { text }, { onEvent: (_, s) => onStep?.(s.done, s.total, s.label) });
  }

  dispose() {
    this.client?.terminate();
  }
}
