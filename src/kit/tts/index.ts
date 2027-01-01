// Two on-device Japanese voices behind the same TtsEngine contract.
import { WorkerClient } from "../core/rpc.ts";
import type { OnProgress, Speech, TtsEngine } from "../core/types.ts";

abstract class WorkerTts implements TtsEngine {
  protected client?: WorkerClient;

  protected abstract spawn(): Worker;
  protected abstract loadArgs(): object;
  protected abstract label: string;

  async load(onProgress?: OnProgress) {
    onProgress?.({ note: this.label });
    this.client = new WorkerClient(this.spawn());
    await this.client.call("load", this.loadArgs());
    onProgress?.({ ratio: 1, note: "ready" });
  }

  synthesize(text: string): Promise<Speech> {
    if (!this.client) throw new Error("TTS is not loaded");
    return this.client.call<Speech>("synthesize", this.synthesizeArgs(text));
  }

  protected synthesizeArgs(text: string): object {
    return { text };
  }

  dispose() {
    this.client?.terminate();
  }
}

/** Koyori-TTS Nano: tiny and very fast. Show its voice terms (licenses.html) to your users. */
export class KoyoriTts extends WorkerTts {
  protected label = "Koyori-TTS Nano (1.6 MB)";
  private coreUrl: string;

  constructor(coreUrl: string) {
    super();
    this.coreUrl = coreUrl;
  }
  protected spawn() {
    return new Worker(new URL("./koyori.worker.ts", import.meta.url), { type: "module" });
  }
  protected loadArgs() {
    return { coreUrl: this.coreUrl };
  }
}

/** chibi-tts with the chibi-yomi reader, from chibi-runtime (~10 MB). */
export class ChibiTts extends WorkerTts {
  protected label = "chibi-tts (10 MB)";
  private voice?: string;

  constructor(voice?: string) {
    super();
    this.voice = voice;
  }
  protected spawn() {
    return new Worker(new URL("./chibi.worker.ts", import.meta.url), { type: "module" });
  }
  protected loadArgs() {
    return { model: "chibi-tts" };
  }
  protected synthesizeArgs(text: string) {
    return { text, voice: this.voice };
  }
}
