import { load } from "chibi-runtime/tts";
import { serve } from "../core/rpc.ts";

let speaker: Awaited<ReturnType<typeof load>>;

serve({
  async load({ model }) {
    speaker = await load(model);
  },
  synthesize({ text, voice }) {
    const { audio, sampleRate } = speaker.speak(text, { voice });
    return { audio: new Float32Array(audio), sampleRate };
  },
});
