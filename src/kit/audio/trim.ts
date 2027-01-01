// A recording is split at its pauses and the user switches the pieces on and off; the file is never changed.
// The same rules as the Android app (Trim.kt).

export type Range = [number, number];
/** One stretch of speech, and whether it is used for the voice. */
export interface Segment { start: number; end: number; on: boolean }

/** Reference audio beyond this is not used. */
export const MAX_REFERENCE_SECONDS = 30;

export const keptSeconds = (keep: Range[]) => keep.reduce((n, [a, b]) => n + b - a, 0);

/** The kept parts joined, with 5 ms fades at the joins so that they do not click. */
export function applyKeep(samples: Float32Array, rate: number, keep?: Range[]): Float32Array {
  if (!keep) return samples;
  const parts = keep
    .map(([a, b]) => [Math.max(0, Math.round(a * rate)), Math.min(samples.length, Math.round(b * rate))])
    .filter(([a, b]) => b > a);
  const out = new Float32Array(parts.reduce((n, [a, b]) => n + b - a, 0));
  let at = 0;
  for (const [a, b] of parts) {
    const fade = Math.min(Math.round(rate * 0.005), (b - a) >> 1);
    for (let i = a; i < b; i++) {
      const edge = Math.min(a > 0 ? i - a : fade, b < samples.length ? b - 1 - i : fade);
      out[at++] = samples[i] * (fade ? Math.min(1, edge / fade) : 1);
    }
  }
  return out;
}

/** The middle of the quietest 20 ms between two times. */
export function quietestAt(samples: Float32Array, rate: number, from: number, to: number): number {
  const window = Math.round(rate * 0.02);
  const step = Math.max(1, window >> 2);
  let best = (from + to) / 2;
  let least = Infinity;
  for (let at = Math.max(0, Math.round(from * rate)); at + window <= Math.min(samples.length, Math.round(to * rate)); at += step) {
    let energy = 0;
    for (let i = at; i < at + window; i++) energy += samples[i] * samples[i];
    if (energy < least) {
      least = energy;
      best = (at + window / 2) / rate;
    }
  }
  return best;
}

const PAUSE = 0.3;
const PAD = 0.08;
const SHORTEST = 0.25;
const LONGEST = 8;

/** The stretches of speech in a recording, split at pauses of 0.3 s; none longer than 8 s. */
export function speechSegments(samples: Float32Array, rate: number): Range[] {
  const hop = Math.floor(rate / 50);
  const levels = Array.from({ length: Math.floor(samples.length / hop) }, (_, f) => {
    let sum = 0;
    for (let i = f * hop; i < (f + 1) * hop; i++) sum += samples[i] * samples[i];
    return Math.sqrt(sum / hop);
  });
  // Speech is what comes within 26 dB of the loud parts.
  const loud = [...levels].sort((a, b) => a - b)[Math.floor((levels.length * 95) / 100)] ?? 0;
  const threshold = Math.max(loud * 0.05, 0.002);
  const runs: Range[] = [];
  let start = -1;
  for (let f = 0; f <= levels.length; f++) {
    const speech = f < levels.length && levels[f] > threshold;
    if (speech && start < 0) start = f;
    if (!speech && start >= 0) {
      const last = runs.at(-1);
      if (last && start * 0.02 - last[1] < PAUSE) last[1] = f * 0.02;
      else runs.push([start * 0.02, f * 0.02]);
      start = -1;
    }
  }
  const split = ([a, b]: Range): Range[] => {
    if (b - a <= LONGEST) return [[a, b]];
    const cut = quietestAt(samples, rate, a + 3, Math.min(a + LONGEST, b - 1));
    return [[a, cut], ...split([cut, b])];
  };
  const long = runs.filter(([a, b]) => b - a >= SHORTEST).flatMap(split);
  const duration = samples.length / rate;
  // A little room on both sides, never into the neighbour.
  return long.map(([a, b], i) => [
    Math.max(a - PAD, i > 0 ? (long[i - 1][1] + a) / 2 : 0),
    Math.min(b + PAD, i < long.length - 1 ? (b + long[i + 1][0]) / 2 : duration),
  ]);
}
