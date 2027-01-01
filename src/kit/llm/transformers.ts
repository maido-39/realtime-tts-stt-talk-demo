// Any transformers.js text-generation model, on WebGPU when the browser has it.
import { WorkerClient } from "../core/rpc.ts";
import type { ChatMessage, GenerateOptions, LlmEngine, OnProgress } from "../core/types.ts";

export interface TransformersLlmConfig {
  model: string;
  revision?: string;
  /** Where ort-wasm-simd-threaded.asyncify.{mjs,wasm} are served. */
  ortBase: string;
}

export interface GpuInfo {
  device: "webgpu" | "wasm";
  dtype: "q4f16" | "q4";
}

/** q4f16 needs shader-f16; without WebGPU the model runs on the CPU (much slower). */
export async function detectGpu(): Promise<GpuInfo> {
  const adapter = await (navigator as any).gpu?.requestAdapter({ powerPreference: "high-performance" });
  if (!adapter) return { device: "wasm", dtype: "q4" };
  return { device: "webgpu", dtype: adapter.features.has("shader-f16") ? "q4f16" : "q4" };
}

export class TransformersLlm implements LlmEngine {
  private client?: WorkerClient;
  private config: TransformersLlmConfig;
  private queue: Promise<unknown> = Promise.resolve();
  info?: GpuInfo;

  constructor(config: TransformersLlmConfig) {
    this.config = config;
  }

  async load(onProgress?: OnProgress) {
    this.info = await detectGpu();
    this.client = new WorkerClient(
      new Worker(new URL("./transformers.worker.ts", import.meta.url), { type: "module" }),
    );
    const label = `${this.info.device} / ${this.info.dtype}`;
    await this.client.call(
      "load",
      { ...this.config, ...this.info },
      {
        onEvent: (name, data) => {
          if (name === "warmup") onProgress?.({ note: `warming up (${label})` });
          else if (data.total)
            onProgress?.({
              ratio: data.loaded / data.total,
              note: `${label} ${(data.loaded / 1e6) | 0} / ${(data.total / 1e6) | 0} MB`,
            });
        },
      },
    );
    onProgress?.({ ratio: 1, note: `ready (${label})` });
  }

  /** Calls run one at a time, so an interrupted reply has fully stopped before the next one begins. */
  generate(messages: ChatMessage[], options: GenerateOptions = {}): Promise<string> {
    const run = this.queue.then(() => this.run(messages, options));
    this.queue = run.catch(() => {});
    return run;
  }

  private async run(messages: ChatMessage[], { onToken, signal, maxTokens = 128 }: GenerateOptions) {
    const client = this.client;
    if (!client) throw new Error("LLM is not loaded");
    signal?.throwIfAborted();
    const abort = () => void client.call("abort").catch(() => {});
    signal?.addEventListener("abort", abort, { once: true });
    try {
      return await client.call<string>(
        "generate",
        { messages, maxTokens },
        { onEvent: (_, piece) => !signal?.aborted && onToken?.(piece) },
      );
    } finally {
      signal?.removeEventListener("abort", abort);
    }
  }

  dispose() {
    this.client?.terminate();
  }
}
