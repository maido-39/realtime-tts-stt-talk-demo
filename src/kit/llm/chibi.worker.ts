import { load } from "chibi-runtime/llm";
import { serve } from "../core/rpc.ts";

let chat: Awaited<ReturnType<typeof load>>;

serve({
  async load({ model }) {
    chat = await load(model);
  },
  generate({ card, messages, maxTokens }) {
    return chat.reply(card, messages, { max: maxTokens });
  },
});
