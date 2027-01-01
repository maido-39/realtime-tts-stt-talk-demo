// Koyori-TTS Nano. The core script (public/vendor/koyori) defines the WASM bytes and the kanji reader.
import { storedBlob, type Asset } from "../core/assets.ts";
import { serve } from "../core/rpc.ts";

let engine: any;
let toKana: (text: string) => string;

const encoder = new TextEncoder();
const decoder = new TextDecoder();
const TOO_LONG = "too long";

async function load({ core: asset }: { core: Asset }) {
  const source = await (await storedBlob(asset)).text();
  // A classic script (upstream build output), so it is evaluated rather than imported.
  const core = new Function(`${source}\nreturn { wasm: nanoWasm, toKana: self.toKana };`)();
  toKana = core.toKana;
  const bytes = Uint8Array.from(atob(core.wasm), (c) => c.charCodeAt(0));
  const deny = () => 8;
  const wasi = {
    proc_exit() {
      throw new Error("Koyori stopped");
    },
    fd_close: deny,
    fd_seek: deny,
    fd_write: deny,
    fd_fdstat_get: deny,
  };
  const { instance } = await WebAssembly.instantiate(bytes, { wasi_snapshot_preview1: wasi });
  engine = instance.exports;
  engine._initialize();
}

/** One utterance, at most 64 phonemes. */
function render(text: string): Int16Array {
  const reading = text
    .split(/([、。？！?!,，\n]+)/)
    .map((s) => (/\p{Script=Han}/u.test(s) ? toKana(s).replace(/\?/g, "") : s))
    .join("");
  const input = encoder.encode(reading + "\0");
  if (input.length > 1025) throw new Error(TOO_LONG);
  new Uint8Array(engine.memory.buffer, engine.text(), input.length).set(input);
  const n = engine.render();
  if (n > 0) return new Int16Array(engine.memory.buffer, engine.pcm(), n).slice();
  const detail = decoder.decode(new Uint8Array(engine.memory.buffer, engine.detail(), 256)).split("\0")[0];
  if (n === -2 || /exceeds|too long/.test(detail)) throw new Error(TOO_LONG);
  return new Int16Array(0);
}

/** Splits in two (preferably at a comma) until every piece fits. */
function renderAll(text: string): Int16Array[] {
  try {
    return [render(text)];
  } catch (error) {
    if ((error as Error).message !== TOO_LONG || text.length < 2) throw error;
    const middle = text.length / 2;
    const commas = [...text.matchAll(/[、,，\s]/g)].map((m) => m.index + 1).filter((i) => i < text.length);
    const cut = commas.sort((a, b) => Math.abs(a - middle) - Math.abs(b - middle))[0] ?? Math.ceil(middle);
    return [...renderAll(text.slice(0, cut)), ...renderAll(text.slice(cut))];
  }
}

serve({
  load,
  synthesize({ text }) {
    const parts = renderAll(text.normalize("NFKC").replace(/°C/g, "℃"));
    const audio = new Float32Array(parts.reduce((n, p) => n + p.length, 0));
    let at = 0;
    for (const part of parts) for (const s of part) audio[at++] = s / 32768;
    return { audio, sampleRate: 24000 };
  },
});
