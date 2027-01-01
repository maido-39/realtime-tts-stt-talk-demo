// The three engine contracts. Anything that implements one of these can be swapped into the pipeline,
// or used on its own in another app.

export interface LoadProgress {
  /** 0..1 when known. */
  ratio?: number;
  note: string;
}
export type OnProgress = (p: LoadProgress) => void;

export interface Engine {
  load(onProgress?: OnProgress): Promise<void>;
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
  /** 16 kHz mono samples in -1..1. */
  push(samples: Float32Array): void;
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
  synthesize(text: string): Promise<Speech>;
}
