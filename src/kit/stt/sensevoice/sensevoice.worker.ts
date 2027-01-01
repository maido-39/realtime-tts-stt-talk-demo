import * as ort from "onnxruntime-web/webgpu";
import { storedBlob, type Asset } from "../../core/assets.ts";
import { serve } from "../../core/rpc.ts";
import { parseTokens, recognize, recognizeTokens } from "./core.ts";

let session: ort.InferenceSession;
let tokens: string[];

serve({
  async load({ model, vocabulary, ortBase }: { model: Asset; vocabulary: Asset; ortBase: string }) {
    ort.env.wasm.wasmPaths = {
      mjs: `${ortBase}ort-wasm-simd-threaded.asyncify.mjs`,
      wasm: `${ortBase}ort-wasm-simd-threaded.asyncify.wasm`,
    };
    ort.env.wasm.numThreads = 1;
    tokens = parseTokens(await (await storedBlob(vocabulary)).text());
    const bytes = new Uint8Array(await (await storedBlob(model)).arrayBuffer());
    session = await ort.InferenceSession.create(bytes, { executionProviders: ["wasm"] });
  },
  tokens({ samples, language }) {
    return recognizeTokens(ort, session, tokens, samples, language);
  },
  recognize({ samples, language }) {
    return recognize(ort, session, tokens, samples, language);
  },
});
