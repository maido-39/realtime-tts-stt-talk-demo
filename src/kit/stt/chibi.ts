// chibi-asr-v2: streaming Japanese speech recognition (WASM SIMD, ~29 MB).
import { download } from "../core/assets.ts";
import { chibiAsset } from "../core/chibiAsset.ts";
import { WorkerClient } from "../core/rpc.ts";
import type { OnStatus, SttEngine, SttOptions, SttSession } from "../core/types.ts";

export class ChibiStt implements SttEngine {
  private client?: WorkerClient;
  private nextSession = 1;
  private model: string;

  constructor(model = "chibi-asr-v2") {
    this.model = model;
  }

  assets() {
    return [chibiAsset(this.model)];
  }

  async load(onStatus?: OnStatus) {
    await download(this.assets());
    onStatus?.("WASM 초기화");
    this.client = new WorkerClient(new Worker(new URL("./chibi.worker.ts", import.meta.url), { type: "module" }));
    await this.client.call("load", { asset: this.assets()[0] });
  }

  start(options: SttOptions = {}): SttSession {
    const client = this.client;
    if (!client) throw new Error("STT is not loaded");
    const session = this.nextSession++;
    client.call("start", { session, options }).catch(console.error);
    const handle: SttSession = {
      onPartial: () => {},
      async push(samples) {
        const text = await client.call<string | null>("push", { session, samples });
        if (text !== null) handle.onPartial(text);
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
