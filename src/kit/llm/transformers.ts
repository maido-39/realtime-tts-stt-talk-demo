// Any transformers.js text-generation model, on WebGPU when the browser has it.
import { download, type Asset } from "../core/assets.ts";
import { WorkerClient } from "../core/rpc.ts";
import type { ChatMessage, GenerateOptions, LlmEngine, OnStatus } from "../core/types.ts";

export interface TransformersLlmConfig {
  model: string;
  revision: string;
  /** Every file of the repository that loading reads, per dtype, with its size. */
  files: Record<string, number>;
  /** Where ort-wasm-simd-threaded.asyncify.{mjs,wasm} are served, and their sizes. */
  ortBase: string;
  ortSizes: { mjs: number; wasm: number };
}

export interface GpuInfo {
  device: "webgpu" | "wasm";
  dtype: "q4f16" | "q4";
}

/** q4f16 needs shader-f16. */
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

  /** Call detect() first: the files depend on what the GPU can do. */
  assets(): Asset[] {
    const { model, revision, files, ortBase, ortSizes } = this.config;
    const dtype = this.info?.dtype ?? "q4f16";
    const other = dtype === "q4" ? "q4f16" : "q4";
    const repo = Object.entries(files)
      .filter(([path]) => !path.includes(`model_${other}.onnx`))
      .map(([path, size]) => ({ name: path.split("/").pop()!, url: `https://huggingface.co/${model}/resolve/${revision}/${path}`, size }));
    const ort = (["mjs", "wasm"] as const).map((kind) => ({
      name: `ONNX Runtime .${kind}`,
      url: `${ortBase}ort-wasm-simd-threaded.asyncify.${kind}`,
      size: ortSizes[kind],
    }));
    return [...ort, ...repo];
  }

  async detect() {
    return (this.info ??= await detectGpu());
  }

  async load(onStatus?: OnStatus) {
    const info = await this.detect();
    // Quantized weights of these exports (GatherBlockQuantized) have no CPU implementation in ONNX Runtime Web.
    if (info.device !== "webgpu") throw new Error("이 모델은 WebGPU가 필요합니다. 이 브라우저에는 없습니다.");
    const assets = this.assets();
    await download(assets);
    this.client = new WorkerClient(
      new Worker(new URL("./transformers.worker.ts", import.meta.url), { type: "module" }),
    );
    const label = info.device === "webgpu" ? `WebGPU ${info.dtype}` : `CPU ${info.dtype}`;
    onStatus?.(`${label}: 가중치를 메모리에 올리는 중`);
    const { model, revision, ortBase } = this.config;
    await this.client.call(
      "load",
      { model, revision, ortBase, assets, ...info },
      { onEvent: (name) => name === "warmup" && onStatus?.(`${label}: 셰이더 컴파일·시험 생성`) },
    );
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
