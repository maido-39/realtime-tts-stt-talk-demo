import { load } from "chibi-runtime/llm";
import { storedBytesChecked } from "../core/assets.ts";
import { serve } from "../core/rpc.ts";

let chat: Awaited<ReturnType<typeof load>>;

serve({
  async load({ asset }) {
    chat = await load(await storedBytesChecked(asset));
  },
  generate({ card, messages, maxTokens }) {
    return chat.reply(card, messages, { max: maxTokens });
  },
});
