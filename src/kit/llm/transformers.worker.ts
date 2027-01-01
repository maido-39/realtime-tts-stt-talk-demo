import {
  env,
  pipeline,
  TextStreamer,
  InterruptableStoppingCriteria,
  type TextGenerationPipeline,
} from "@huggingface/transformers";
import { serve } from "../core/rpc.ts";

let generator: TextGenerationPipeline;
const stopping = new InterruptableStoppingCriteria();

serve({
  async load({ model, revision, device, dtype, ortBase }, emit) {
    const wasm = env.backends.onnx.wasm!;
    wasm.wasmPaths = {
      mjs: `${ortBase}ort-wasm-simd-threaded.asyncify.mjs`,
      wasm: `${ortBase}ort-wasm-simd-threaded.asyncify.wasm`,
    };
    const files = new Map<string, { loaded: number; total: number }>();
    generator = (await pipeline("text-generation", model, {
      revision,
      device,
      dtype,
      progress_callback: (p: any) => {
        if (p.status !== "progress") return;
        files.set(p.file, { loaded: p.loaded, total: p.total });
        let loaded = 0;
        let total = 0;
        for (const f of files.values()) (loaded += f.loaded), (total += f.total);
        emit("progress", { loaded, total });
      },
    })) as TextGenerationPipeline;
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
