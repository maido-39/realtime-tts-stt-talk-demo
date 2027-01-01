// SenseVoice-Small int8 (about 240 MB) on the CPU. Not streaming: text appears when an utterance ends.
// Model license: FunASR Model Open Source License Agreement.
import { SAMPLE_RATE } from "../../audio/mic.ts";
import { download, type Asset } from "../../core/assets.ts";
import { WorkerClient } from "../../core/rpc.ts";
import type { OnStatus, SttEngine, SttSession } from "../../core/types.ts";
import type { SenseVoiceLanguage } from "./core.ts";

const BASE =
  "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07/";

/** Longer audio is cut into pieces of at most this, at the quietest point near the end. */
const MAX_PIECE = 20 * SAMPLE_RATE;
const SEARCH = 5 * SAMPLE_RATE;

export interface SenseVoiceConfig {
  language?: SenseVoiceLanguage;
  ortBase: string;
  ortSizes: { mjs: number; wasm: number };
}

function quietest(samples: Float32Array): number {
  const window = SAMPLE_RATE / 10;
  let best = MAX_PIECE;
  let least = Infinity;
  for (let at = MAX_PIECE - SEARCH; at + window <= MAX_PIECE; at += window) {
    let energy = 0;
    for (let i = at; i < at + window; i++) energy += samples[i] * samples[i];
    if (energy < least) {
      least = energy;
      best = at + window / 2;
    }
  }
  return best;
}

export class SenseVoiceStt implements SttEngine {
  private client?: WorkerClient;
  private config: SenseVoiceConfig;

  constructor(config: SenseVoiceConfig) {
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
      { name: "sensevoice int8", url: `${BASE}model.int8.onnx`, size: 239233841 },
      { name: "sensevoice tokens", url: `${BASE}tokens.txt`, size: 315894 },
    ];
  }

  async load(onStatus?: OnStatus) {
    const assets = this.assets();
    await download(assets);
    onStatus?.("SenseVoice를 메모리에 올리는 중");
    this.client = new WorkerClient(new Worker(new URL("./sensevoice.worker.ts", import.meta.url), { type: "module" }));
    await this.client.call("load", { model: assets[2], vocabulary: assets[3], ortBase: this.config.ortBase });
  }

  /** Timed tokens of a whole recording (16 kHz), read in pieces; for cutting recordings by their text. */
  async timedTokens(samples: Float32Array, onProgress: (done: number, total: number) => void = () => {}) {
    const client = this.client;
    if (!client) throw new Error("STT is not loaded");
    const out: { text: string; time: number }[] = [];
    let at = 0;
    while (at < samples.length) {
      const rest = samples.subarray(at);
      const size = rest.length > MAX_PIECE ? quietest(rest) : rest.length;
      onProgress(at / SAMPLE_RATE, samples.length / SAMPLE_RATE);
      const found = await client.call<{ text: string; time: number }[]>("tokens", {
        samples: rest.slice(0, size), language: this.config.language ?? "auto",
      });
      out.push(...found.map((t) => ({ text: t.text, time: t.time + at / SAMPLE_RATE })));
      at += size;
    }
    return out;
  }

  start(): SttSession {
    const client = this.client;
    if (!client) throw new Error("STT is not loaded");
    const language = this.config.language ?? "auto";
    let buffer = new Float32Array(0);
    const texts: string[] = [];
    let cancelled = false;
    // Recognition runs one piece at a time, in order.
    let queue: Promise<unknown> = Promise.resolve();
    const run = (samples: Float32Array) =>
      (queue = queue.then(async () => {
        if (cancelled) return;
        const text = await client.call<string>("recognize", { samples, language });
        if (text) texts.push(text);
      }));
    const handle: SttSession = {
      onPartial: () => {},
      async push(samples) {
        const joined = new Float32Array(buffer.length + samples.length);
        joined.set(buffer);
        joined.set(samples, buffer.length);
        buffer = joined;
        while (buffer.length >= MAX_PIECE) {
          const cut = quietest(buffer);
          const piece = buffer.slice(0, cut);
          buffer = buffer.slice(cut);
          await run(piece);
          handle.onPartial(texts.join(" "));
        }
      },
      async finish() {
        await run(buffer);
        buffer = new Float32Array(0);
        return texts.join(" ");
      },
      cancel: () => void (cancelled = true),
    };
    return handle;
  }

  dispose() {
    this.client?.terminate();
  }
}
