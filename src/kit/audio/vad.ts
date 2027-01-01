// A dependency-free energy VAD with an adaptive noise floor. Replace it behind the same push()
// if you need something stronger (Silero, MaAI, ...).
import { FRAME, SAMPLE_RATE } from "./mic.ts";

export interface VadOptions {
  /** Silence that ends an utterance. */
  silenceMs?: number;
  /** Lowest RMS ever treated as speech. */
  minRms?: number;
}

export type VadEvent =
  | { type: "start"; frames: Float32Array[] } // includes the pre-roll
  | { type: "speech"; frame: Float32Array }
  | { type: "end" }
  | null;

const FRAME_MS = (FRAME / SAMPLE_RATE) * 1000;
const PREROLL = 10; // 320 ms, so the first consonant is not cut off
const ONSET = 3; // consecutive loud frames that start an utterance
const MAX_MS = 20000;

export class EnergyVad {
  silenceMs: number;
  minRms: number;
  level = 0;
  private noise = 0.003;
  private recent: Float32Array[] = [];
  private loud = 0;
  private quietMs = 0;
  private speechMs = 0;
  private active = false;

  constructor({ silenceMs = 600, minRms = 0.01 }: VadOptions = {}) {
    this.silenceMs = silenceMs;
    this.minRms = minRms;
  }

  push(frame: Float32Array): VadEvent {
    let sum = 0;
    for (const s of frame) sum += s * s;
    this.level = Math.sqrt(sum / frame.length);
    const threshold = Math.max(this.minRms, this.noise * 3);

    if (!this.active) {
      this.recent.push(frame);
      if (this.recent.length > PREROLL) this.recent.shift();
      if (this.level > threshold) this.loud++;
      else {
        this.loud = 0;
        this.noise = this.noise * 0.95 + this.level * 0.05;
      }
      if (this.loud < ONSET) return null;
      this.active = true;
      this.quietMs = this.speechMs = 0;
      const frames = this.recent;
      this.recent = [];
      return { type: "start", frames };
    }

    this.speechMs += FRAME_MS;
    this.quietMs = this.level > threshold * 0.6 ? 0 : this.quietMs + FRAME_MS;
    if (this.quietMs >= this.silenceMs || this.speechMs >= MAX_MS) {
      this.reset();
      return { type: "end" };
    }
    return { type: "speech", frame };
  }

  reset() {
    this.active = false;
    this.recent = [];
    this.loud = 0;
  }
}
