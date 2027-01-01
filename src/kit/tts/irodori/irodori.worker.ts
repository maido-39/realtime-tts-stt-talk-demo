import * as ort from "onnxruntime-web/webgpu";
import { storedBlob, type Asset } from "../../core/assets.ts";
import { serve } from "../../core/rpc.ts";
import { TextEncoderInput, encodeSpeaker, synthesize, type Sessions, type Speaker } from "./core.ts";

let sessions: Sessions;
let tokenizer: TextEncoderInput;
let speaker: Speaker | undefined;
let files: Record<string, Asset>;
let provider: "webgpu" | "wasm";

async function open(name: string) {
  const model = new Uint8Array(await (await storedBlob(files[`${name}.onnx`])).arrayBuffer());
  return ort.InferenceSession.create(model, {
    executionProviders: [provider],
    externalData: [{ path: `${name}.onnx.data`, data: await storedBlob(files[`${name}.onnx.data`]) }],
  });
}

const json = async (name: string) => JSON.parse(await (await storedBlob(files[name])).text());

serve({
  async load({ assets, ortBase, ep }, emit) {
    ort.env.wasm.wasmPaths = {
      mjs: `${ortBase}ort-wasm-simd-threaded.asyncify.mjs`,
      wasm: `${ortBase}ort-wasm-simd-threaded.asyncify.wasm`,
    };
    ort.env.wasm.numThreads = 1;
    provider = ep;
    files = Object.fromEntries((assets as Asset[]).map((a) => [a.url.split("/").pop()!, a]));
    tokenizer = new TextEncoderInput(
      await json("tokenizer_text.json"),
      await json("tokenizer_config.json"),
      await json("forced_splits.json"),
    );
    const opened: any = {};
    const names = ["encoder", "duration", "dit", "decoder"] as const;
    for (const [i, name] of names.entries()) {
      emit("status", `모델 올리는 중 ${i + 1}/${names.length} (${name})`);
      opened[name] = await open(name);
    }
    sessions = opened;
  },
  async reference({ recordings }, emit) {
    // The two reference encoders are only needed here, so their memory is given back afterwards.
    emit("status", "레퍼런스 음성 분석 중");
    const dac = await open("dac_encoder");
    const encoder = await open("speaker");
    try {
      speaker = await encodeSpeaker(ort, dac, encoder, recordings, (i, n) =>
        emit("status", `레퍼런스 음성 분석 중 ${i + 1}/${n}`),
      );
    } finally {
      await dac.release();
      await encoder.release();
    }
    return speaker;
  },
  async useVoice({ voice }) {
    speaker = voice;
  },
  async synthesize({ text }, emit) {
    if (!speaker) throw new Error("레퍼런스 음성을 먼저 넣어 주세요.");
    const audio = await synthesize(ort, sessions, tokenizer.encode(text), speaker, (done, total, label) =>
      emit("step", { done, total, label }),
    );
    return { audio, sampleRate: 48000 };
  },
});
