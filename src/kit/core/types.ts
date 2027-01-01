// The three engine contracts. Anything that implements one of these can be swapped into the pipeline,
// or used on its own in another app.

import type { Asset } from "./assets.ts";

/** What an engine is doing right now, for display. */
export type OnStatus = (note: string) => void;

export type OnStep = (done: number, total: number, label: string) => void;

export interface Engine {
  /** The files to download, with exact sizes, so an app can show one total before loading. */
  assets(): Asset[];
  /** Downloads whatever is still missing, then initialises. */
  load(onStatus?: OnStatus): Promise<void>;
  dispose(): void;
}

export interface SttOptions {
  /** Words to prefer, written as they should appear. */
  words?: string[];
  /** Keep えー / あの fillers. */
  fillers?: boolean;
  /** 1 = greedy (fastest); larger is more accurate. */
  beam?: number;
}

export interface SttSession {
  /** 16 kHz mono samples in -1..1. Resolves once they are recognised (await it to pace a file). */
  push(samples: Float32Array): Promise<void>;
  onPartial: (text: string) => void;
  finish(): Promise<string>;
  cancel(): void;
}

export interface SttEngine extends Engine {
  start(options?: SttOptions): SttSession;
}

export interface ChatMessage {
  role: "system" | "user" | "assistant";
  content: string;
}

export interface GenerateOptions {
  onToken?: (piece: string) => void;
  signal?: AbortSignal;
  maxTokens?: number;
}

export interface LlmEngine extends Engine {
  generate(messages: ChatMessage[], options?: GenerateOptions): Promise<string>;
}

export interface Speech {
  audio: Float32Array;
  sampleRate: number;
}

export interface TtsEngine extends Engine {
  /** Slow engines report their inner steps. */
  synthesize(text: string, onStep?: OnStep): Promise<Speech>;
}
