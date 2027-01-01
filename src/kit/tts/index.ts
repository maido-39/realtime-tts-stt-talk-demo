// Two on-device Japanese voices behind the same TtsEngine contract.
import { download, type Asset } from "../core/assets.ts";
import { chibiAsset } from "../core/chibiAsset.ts";
import { WorkerClient } from "../core/rpc.ts";
import type { OnStatus, Speech, TtsEngine } from "../core/types.ts";

abstract class WorkerTts implements TtsEngine {
  protected client?: WorkerClient;

  abstract assets(): Asset[];
  protected abstract spawn(): Worker;
  protected abstract loadArgs(): object;

  async load(onStatus?: OnStatus) {
    await download(this.assets());
    onStatus?.("WASM 초기화");
    this.client = new WorkerClient(this.spawn());
    await this.client.call("load", this.loadArgs());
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
  private core: Asset;

  /** Where koyori-core.js is served, and its size in bytes. */
  constructor(url: string, size: number) {
    super();
    this.core = { name: "koyori-core.js", url, size };
  }
  assets() {
    return [this.core];
  }
  protected spawn() {
    return new Worker(new URL("./koyori.worker.ts", import.meta.url), { type: "module" });
  }
  protected loadArgs() {
    return { core: this.core };
  }
}

/** chibi-tts with the chibi-yomi reader, from chibi-runtime. */
export class ChibiTts extends WorkerTts {
  private voice?: string;

  constructor(voice?: string) {
    super();
    this.voice = voice;
  }
  assets() {
    return [chibiAsset("chibi-tts"), chibiAsset("chibi-yomi"), chibiAsset("chibi-yomi:words")];
  }
  protected spawn() {
    return new Worker(new URL("./chibi.worker.ts", import.meta.url), { type: "module" });
  }
  protected loadArgs() {
    const [voiceModel, reader, words] = this.assets();
    return { voiceModel, reader, words };
  }
  protected synthesizeArgs(text: string) {
    return { text, voice: this.voice };
  }
}
