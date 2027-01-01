// Gapless queued playback of synthesized speech.
import type { Speech } from "../core/types.ts";

export class Player {
  private context?: AudioContext;
  private sources = new Set<AudioBufferSourceNode>();
  private endsAt = 0;
  private startedAt = 0;
  onIdle: () => void = () => {};

  /** Call from a user gesture, or the browser keeps the audio muted. */
  async unlock() {
    this.context ??= new AudioContext();
    await this.context.resume();
  }

  get busy() {
    return this.sources.size > 0;
  }

  /** Returns the seconds until this clip starts to sound. */
  play({ audio, sampleRate }: Speech): number {
    const context = this.context;
    if (!context || !audio.length) return 0;
    const buffer = context.createBuffer(1, audio.length, sampleRate);
    buffer.getChannelData(0).set(audio);
    const source = context.createBufferSource();
    source.buffer = buffer;
    source.connect(context.destination);
    if (!this.sources.size) this.startedAt = context.currentTime;
    const at = Math.max(context.currentTime, this.endsAt);
    this.endsAt = at + buffer.duration;
    this.sources.add(source);
    source.onended = () => {
      this.sources.delete(source);
      if (!this.sources.size) this.onIdle();
    };
    source.start(at);
    return at - context.currentTime;
  }

  /** Seconds played and queued of the speech being played now. */
  get progress() {
    const now = this.context?.currentTime ?? 0;
    const total = this.busy ? this.endsAt - this.startedAt : 0;
    return { played: Math.min(total, Math.max(0, now - this.startedAt)), total };
  }

  stop() {
    for (const source of this.sources) {
      source.onended = null;
      source.stop();
    }
    this.sources.clear();
    this.endsAt = 0;
  }
}
