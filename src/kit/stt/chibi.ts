// chibi-asr-v2: streaming Japanese speech recognition (WASM SIMD, ~29 MB).
import { WorkerClient } from "../core/rpc.ts";
import type { OnProgress, SttEngine, SttOptions, SttSession } from "../core/types.ts";

export class ChibiStt implements SttEngine {
  private client?: WorkerClient;
  private nextSession = 1;
  private model: string;

  constructor(model = "chibi-asr-v2") {
    this.model = model;
  }

  async load(onProgress?: OnProgress) {
    onProgress?.({ note: "chibi-asr-v2 (29 MB)" });
    this.client = new WorkerClient(new Worker(new URL("./chibi.worker.ts", import.meta.url), { type: "module" }));
    await this.client.call("load", { model: this.model });
    onProgress?.({ ratio: 1, note: "ready" });
  }

  start(options: SttOptions = {}): SttSession {
    const client = this.client;
    if (!client) throw new Error("STT is not loaded");
    const session = this.nextSession++;
    client.call("start", { session, options }).catch(console.error);
    const handle: SttSession = {
      onPartial: () => {},
      push(samples) {
        client
          .call<string | null>("push", { session, samples })
          .then((text) => text !== null && handle.onPartial(text))
          .catch(console.error);
      },
      finish: () => client.call<string>("finish", { session }),
      cancel: () => void client.call("cancel", { session }).catch(() => {}),
    };
    return handle;
  }

  dispose() {
    this.client?.terminate();
  }
}
