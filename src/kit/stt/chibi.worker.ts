import { load } from "chibi-runtime/asr-v2";
import { serve } from "../core/rpc.ts";

let recognizer: Awaited<ReturnType<typeof load>>;
const streams = new Map<number, ReturnType<typeof recognizer.stream>>();

serve({
  async load({ model }) {
    recognizer = await load(model);
  },
  start({ session, options }) {
    streams.set(session, recognizer.stream(options));
  },
  push({ session, samples }) {
    const texts = streams.get(session)?.accept(samples) ?? [];
    return texts.length ? texts[texts.length - 1] : null;
  },
  finish({ session }) {
    const stream = streams.get(session);
    if (!stream) return "";
    streams.delete(session);
    const text = stream.finish();
    stream.free();
    return text;
  },
  cancel({ session }) {
    streams.get(session)?.free();
    streams.delete(session);
  },
});
