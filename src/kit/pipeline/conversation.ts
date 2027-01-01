// Mic -> VAD -> STT -> LLM -> TTS -> speaker, with the stages overlapping to keep latency low.
// Knows only the engine contracts, never a specific model.
import { Mic } from "../audio/mic.ts";
import { Player } from "../audio/player.ts";
import { EnergyVad } from "../audio/vad.ts";
import type { ChatMessage, LlmEngine, SttEngine, SttOptions, SttSession, TtsEngine } from "../core/types.ts";
import { SentenceChunker } from "./chunker.ts";

export type State = "off" | "listening" | "hearing" | "thinking" | "speaking";

/** Milliseconds. `total` runs from the end of the user's speech to the first sound of the reply. */
export interface Timings {
  endpoint?: number;
  stt?: number;
  llmFirstToken?: number;
  ttsFirst?: number;
  total?: number;
}

export interface ConversationEvents {
  state?(state: State): void;
  level?(rms: number): void;
  partial?(text: string): void;
  user?(text: string): void;
  reply?(textSoFar: string): void;
  timings?(t: Timings): void;
  error?(error: Error): void;
}

export interface ConversationConfig {
  stt: SttEngine;
  /** Without an LLM the pipeline repeats what it heard (useful to test STT and TTS). */
  llm?: LlmEngine;
  tts: TtsEngine;
  systemPrompt: string;
  sttOptions?: () => SttOptions;
  /** Let the user interrupt the reply. Needs headphones or good echo cancellation. */
  bargeIn?: () => boolean;
  events?: ConversationEvents;
}

const HISTORY = 8; // messages kept for context
const ECHO_TAIL_MS = 300;

export class Conversation {
  readonly vad = new EnergyVad();
  private mic = new Mic();
  private player = new Player();
  private history: ChatMessage[] = [];
  private session?: SttSession;
  private turn?: AbortController;
  private deafUntil = 0;
  private state: State = "off";
  private config: ConversationConfig;

  constructor(config: ConversationConfig) {
    this.config = config;
    this.player.onIdle = () => {
      this.deafUntil = performance.now() + ECHO_TAIL_MS;
      if (!this.turn && this.state === "speaking") this.set("listening");
    };
  }

  async start() {
    await this.player.unlock();
    await this.mic.start((frame) => this.hear(frame));
    this.set("listening");
  }

  stop() {
    this.mic.stop();
    this.interrupt();
    this.session?.cancel();
    this.session = undefined;
    this.vad.reset();
    this.set("off");
  }

  /** A typed turn: everything after STT. */
  async say(text: string) {
    await this.player.unlock();
    this.interrupt();
    this.session?.cancel();
    this.session = undefined;
    this.vad.reset();
    await this.respond(text, performance.now(), {});
  }

  /** Stops the current reply. */
  interrupt() {
    this.turn?.abort();
    this.turn = undefined;
    this.player.stop();
    if (this.state === "thinking" || this.state === "speaking") this.set(this.idle());
  }

  reset() {
    this.interrupt();
    this.history = [];
  }

  private idle(): State {
    return this.state === "off" ? "off" : "listening";
  }

  private set(state: State) {
    this.state = state;
    this.config.events?.state?.(state);
  }

  private hear(frame: Float32Array) {
    const busy = !!this.turn || this.player.busy || performance.now() < this.deafUntil;
    if (busy && !this.session && !this.config.bargeIn?.()) {
      this.vad.reset();
      return;
    }
    const event = this.vad.push(frame);
    this.config.events?.level?.(this.vad.level);
    if (!event) return;

    if (event.type === "start") {
      this.interrupt();
      this.session = this.config.stt.start(this.config.sttOptions?.());
      this.session.onPartial = (text) => this.config.events?.partial?.(text);
      for (const f of event.frames) this.session.push(f);
      this.set("hearing");
    } else if (event.type === "speech") {
      this.session?.push(event.frame);
    } else {
      void this.endOfSpeech();
    }
  }

  private async endOfSpeech() {
    const session = this.session;
    if (!session) return;
    this.session = undefined;
    const endpoint = this.vad.silenceMs;
    const ended = performance.now() - endpoint; // when the user actually stopped
    const turn = (this.turn = new AbortController());
    this.set("thinking");
    try {
      const before = performance.now();
      const text = (await session.finish()).trim();
      if (turn.signal.aborted) return;
      if (!text) {
        this.turn = undefined;
        this.set("listening");
        return;
      }
      await this.respond(text, ended, { endpoint, stt: performance.now() - before }, turn);
    } catch (error) {
      this.fail(turn, error);
    }
  }

  private async respond(text: string, ended: number, timings: Timings, turn = new AbortController()) {
    this.turn = turn;
    const { signal } = turn;
    const { llm, tts, events } = this.config;
    events?.user?.(text);
    this.set("thinking");

    let speech = Promise.resolve();
    let failure: unknown;
    const chunker = new SentenceChunker((chunk) => {
      // Synthesis runs in its own worker, in order, while the LLM keeps generating.
      speech = speech
        .then(async () => {
          if (signal.aborted) return;
          const before = performance.now();
          const clip = await tts.synthesize(chunk);
          if (signal.aborted) return;
          const first = timings.ttsFirst === undefined;
          const wait = this.player.play(clip);
          if (first) {
            timings.ttsFirst = performance.now() - before;
            timings.total = performance.now() + wait * 1000 - ended;
            events?.timings?.(timings);
          }
          this.set("speaking");
        })
        .catch((error) => void (failure ??= error));
    });

    try {
      let reply = "";
      const asked: ChatMessage = { role: "user", content: text };
      const onToken = (piece: string) => {
        if (signal.aborted) return;
        timings.llmFirstToken ??= performance.now() - started;
        reply += piece;
        events?.reply?.(reply);
        chunker.push(piece);
      };
      const started = performance.now();
      if (llm) {
        const messages: ChatMessage[] = [
          { role: "system", content: this.config.systemPrompt },
          ...this.history,
          asked,
        ];
        await llm.generate(messages, { onToken, signal });
      } else {
        onToken(text);
      }
      if (signal.aborted) return;
      chunker.flush();
      this.history = [...this.history, asked, { role: "assistant" as const, content: reply }].slice(-HISTORY);
      await speech;
      if (failure) throw failure;
      if (signal.aborted) return;
      this.turn = undefined;
      if (!this.player.busy) this.set(this.idle());
    } catch (error) {
      this.fail(turn, error);
    }
  }

  private fail(turn: AbortController, error: unknown) {
    if (turn.signal.aborted) return;
    this.turn = undefined;
    this.set(this.idle());
    this.config.events?.error?.(error instanceof Error ? error : new Error(String(error)));
  }
}
