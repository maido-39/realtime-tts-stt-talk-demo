// Mic -> VAD -> STT -> LLM -> TTS -> speaker, with the stages overlapping to keep latency low.
// Knows only the engine contracts, never a specific model.
import { Mic, type MicStep } from "../audio/mic.ts";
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

/** Live numbers of the turn in progress; read them as often as you like. */
export interface Activity {
  /** Length of the utterance being heard, and how long it has been quiet, out of `silenceMs`. */
  speechMs: number;
  quietMs: number;
  silenceMs: number;
  /** Set once the recogniser has returned. */
  sttDone: boolean;
  sttSince?: number;
  llmSince?: number;
  llmDone: boolean;
  tokens: number;
  tokensPerSecond: number;
  chunksQueued: number;
  chunksSpoken: number;
  ttsStep?: { done: number; total: number; label: string };
  played: number;
  playTotal: number;
}

const blank = () => ({
  sttDone: false, sttSince: undefined as number | undefined, llmSince: undefined as number | undefined,
  llmDone: false, tokens: 0, firstAt: 0, lastAt: 0, chunksQueued: 0, chunksSpoken: 0,
  ttsStep: undefined as { done: number; total: number; label: string } | undefined,
});

export interface ConversationEvents {
  state?(state: State): void;
  level?(rms: number): void;
  partial?(text: string): void;
  user?(text: string): void;
  reply?(textSoFar: string): void;
  /** Text handed to speak(), as it starts. */
  readOut?(text: string): void;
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
  private now = blank();

  activity(): Activity {
    const { firstAt, lastAt, ...n } = this.now;
    const { played, total } = this.player.progress;
    const heard = this.vad.active;
    return {
      ...n,
      speechMs: heard ? this.vad.speechMs : 0,
      quietMs: heard ? this.vad.quietMs : 0,
      silenceMs: this.vad.silenceMs,
      tokensPerSecond: lastAt > firstAt ? ((n.tokens - 1) * 1000) / (lastAt - firstAt) : 0,
      played,
      playTotal: total,
    };
  }

  constructor(config: ConversationConfig) {
    this.config = config;
    this.player.onIdle = () => {
      this.deafUntil = performance.now() + ECHO_TAIL_MS;
      if (!this.turn && this.state === "speaking") this.set("listening");
    };
  }

  async start(onStep?: (step: MicStep) => void) {
    const unlocked = this.player.unlock();
    await this.mic.start((frame) => this.hear(frame), onStep);
    await unlocked;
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
    this.now = blank();
    await this.respond(text, performance.now(), {});
  }

  /** Reads the text aloud as it is, without the LLM. */
  async speak(text: string) {
    await this.player.unlock();
    this.interrupt();
    this.now = blank();
    await this.respond(text, performance.now(), {}, new AbortController(), true);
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
      this.now = blank();
      this.session = this.config.stt.start(this.config.sttOptions?.());
      this.session.onPartial = (text) => this.config.events?.partial?.(text);
      for (const f of event.frames) this.push(f);
      this.set("hearing");
    } else if (event.type === "speech") {
      this.push(event.frame);
    } else {
      void this.endOfSpeech();
    }
  }

  private push(frame: Float32Array) {
    // Live audio is not paced; finish() is queued behind every push.
    this.session?.push(frame).catch((error) => this.config.events?.error?.(error));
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
      const before = (this.now.sttSince = performance.now());
      const text = (await session.finish()).trim();
      this.now.sttDone = true;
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

  private async respond(text: string, ended: number, timings: Timings, turn = new AbortController(), readOnly = false) {
    this.turn = turn;
    const { signal } = turn;
    const { tts, events } = this.config;
    const llm = readOnly ? undefined : this.config.llm;
    if (readOnly) events?.readOut?.(text);
    else events?.user?.(text);
    this.set("thinking");

    let speech = Promise.resolve();
    let failure: unknown;
    const now = this.now;
    const chunker = new SentenceChunker((chunk) => {
      now.chunksQueued++;
      // Synthesis runs in its own worker, in order, while the LLM keeps generating.
      speech = speech
        .then(async () => {
          if (signal.aborted) return;
          const before = performance.now();
          const clip = await tts.synthesize(chunk, (done, total, label) => (now.ttsStep = { done, total, label }));
          now.ttsStep = undefined;
          if (signal.aborted) return;
          const first = timings.ttsFirst === undefined;
          const wait = this.player.play(clip);
          if (first) {
            timings.ttsFirst = performance.now() - before;
            timings.total = performance.now() + wait * 1000 - ended;
            if (!readOnly) events?.timings?.(timings);
          }
          now.chunksSpoken++;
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
        now.tokens++;
        now.lastAt = performance.now();
        now.firstAt ||= now.lastAt;
        reply += piece;
        events?.reply?.(reply);
        chunker.push(piece);
      };
      const started = (now.llmSince = performance.now());
      if (llm) {
        const messages: ChatMessage[] = [
          { role: "system", content: this.config.systemPrompt },
          ...this.history,
          asked,
        ];
        await llm.generate(messages, { onToken, signal });
      } else {
        // Reading aloud, or echo mode: no model in between.
        if (readOnly) chunker.push(text);
        else onToken(text);
      }
      if (signal.aborted) return;
      now.llmDone = true;
      chunker.flush();
      if (!readOnly) this.history = [...this.history, asked, { role: "assistant" as const, content: reply }].slice(-HISTORY);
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
