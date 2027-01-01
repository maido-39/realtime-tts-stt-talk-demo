// chibi-llm: a 71 MB Japanese character-chat model on the CPU. No token streaming.
import { WorkerClient } from "../core/rpc.ts";
import type { ChatMessage, GenerateOptions, LlmEngine, OnProgress } from "../core/types.ts";

export class ChibiLlm implements LlmEngine {
  private client?: WorkerClient;
  private model: string;

  constructor(model = "chibi-llm") {
    this.model = model;
  }

  async load(onProgress?: OnProgress) {
    onProgress?.({ note: "chibi-llm (71 MB)" });
    this.client = new WorkerClient(new Worker(new URL("./chibi.worker.ts", import.meta.url), { type: "module" }));
    await this.client.call("load", { model: this.model });
    onProgress?.({ ratio: 1, note: "ready (CPU)" });
  }

  /** The system message is used as the character card. */
  async generate(messages: ChatMessage[], { onToken, signal, maxTokens = 96 }: GenerateOptions = {}) {
    if (!this.client) throw new Error("LLM is not loaded");
    signal?.throwIfAborted();
    const card = messages.find((m) => m.role === "system")?.content ?? "";
    const text = await this.client.call<string>("generate", {
      card,
      messages: messages.filter((m) => m.role !== "system"),
      maxTokens,
    });
    signal?.throwIfAborted();
    onToken?.(text);
    return text;
  }

  dispose() {
    this.client?.terminate();
  }
}
