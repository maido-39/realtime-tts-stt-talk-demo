import {
  env,
  pipeline,
  TextStreamer,
  InterruptableStoppingCriteria,
  type TextGenerationPipeline,
} from "@huggingface/transformers";
import { storedBlob, type Asset } from "../core/assets.ts";
import { serve } from "../core/rpc.ts";

let generator: TextGenerationPipeline;
const stopping = new InterruptableStoppingCriteria();

serve({
  async load({ model, revision, device, dtype, ortBase, assets }, emit) {
    const wasm = env.backends.onnx.wasm!;
    wasm.wasmPaths = {
      mjs: `${ortBase}ort-wasm-simd-threaded.asyncify.mjs`,
      wasm: `${ortBase}ort-wasm-simd-threaded.asyncify.wasm`,
    };
    // The files are already on the device; transformers.js reads them from our store.
    const stored = new Map((assets as Asset[]).map((a) => [a.url, a]));
    env.allowLocalModels = false;
    env.useBrowserCache = false;
    env.useCustomCache = true;
    env.customCache = {
      async match(key: string) {
        const asset = stored.get(String(key));
        if (!asset) return undefined;
        const type = asset.url.endsWith(".mjs") ? "text/javascript" : "application/octet-stream";
        return new Response(await storedBlob(asset), {
          headers: { "content-type": type, "content-length": String(asset.size) },
        });
      },
      async put() {},
    };
    generator = (await pipeline("text-generation", model, { revision, device, dtype })) as TextGenerationPipeline;
    // Compile the shaders now, not on the user's first sentence.
    emit("warmup", null);
    await generator([{ role: "user", content: "こんにちは" }], { max_new_tokens: 2 });
  },
  async generate({ messages, maxTokens }, emit) {
    stopping.reset();
    let text = "";
    const streamer = new TextStreamer(generator.tokenizer, {
      skip_prompt: true,
      skip_special_tokens: true,
      callback_function: (piece: string) => {
        text += piece;
        emit("token", piece);
      },
    });
    await generator(messages, {
      max_new_tokens: maxTokens,
      do_sample: true,
      temperature: 0.3,
      top_k: 50,
      repetition_penalty: 1.05,
      streamer,
      stopping_criteria: stopping,
    });
    return text;
  },
  abort() {
    stopping.interrupt();
  },
});
