import { load } from "chibi-runtime/tts";
import { load as loadYomi } from "chibi-runtime/yomi";
import { storedBytesChecked } from "../core/assets.ts";
import { serve } from "../core/rpc.ts";

let speaker: Awaited<ReturnType<typeof load>>;

serve({
  async load({ voiceModel, reader, words }) {
    const dictionary = new TextDecoder().decode(await storedBytesChecked(words));
    speaker = await load(await storedBytesChecked(voiceModel), {
      reader: await loadYomi(await storedBytesChecked(reader), { words: dictionary }),
    });
  },
  synthesize({ text, voice }) {
    const { audio, sampleRate } = speaker.speak(text, { voice });
    return { audio: new Float32Array(audio), sampleRate };
  },
});
