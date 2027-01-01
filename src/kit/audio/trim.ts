// Cutting recordings without touching the files: a recording keeps a list of the parts to use, in seconds.
// The text units come from speech recognition; each one owns the audio up to the next one, cut at a quiet point.

export type Range = [number, number];
export interface Token { text: string; time: number }
export interface Unit { start: number; end: number; text: string }

/** Reference audio beyond this is not used. */
export const MAX_REFERENCE_SECONDS = 30;

const MIN = 0.02;

function merge(ranges: Range[]): Range[] {
  const out: Range[] = [];
  for (const [a, b] of [...ranges].sort((x, y) => x[0] - y[0])) {
    const last = out.at(-1);
    if (last && a <= last[1] + 1e-3) last[1] = Math.max(last[1], b);
    else out.push([a, b]);
  }
  return out.filter(([a, b]) => b - a >= MIN);
}

export const addRange = (keep: Range[], a: number, b: number) => merge([...keep, [a, b]]);
export const removeRange = (keep: Range[], a: number, b: number) =>
  merge(keep.flatMap(([from, to]): Range[] => [[from, Math.min(to, a)], [Math.max(from, b), to]]));
export const onlyRange = (keep: Range[], a: number, b: number) =>
  merge(keep.map(([from, to]): Range => [Math.max(from, a), Math.min(to, b)]));
export const keptSeconds = (keep: Range[]) => keep.reduce((n, [a, b]) => n + b - a, 0);
/** How much of [a, b] is kept, 0 to 1. */
export const keptShare = (keep: Range[], a: number, b: number) => keptSeconds(onlyRange(keep, a, b)) / Math.max(b - a, 1e-6);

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

const PUNCTUATION = /[。、．，.,!?！？…]$/;
const PAUSE = 0.35;
const LONGEST = 1.2;

/** Words (or, where the script has no spaces, short phrases) that together cover the whole recording. */
export function textUnits(tokens: Token[], samples: Float32Array, rate: number): Unit[] {
  const groups: Token[][] = [];
  // A word marker recognised on its own belongs to the token after it.
  let marked = false;
  tokens = tokens.flatMap((t) => {
    if (!t.text.replaceAll("▁", "")) return (marked = true), [];
    const out = marked && !t.text.startsWith("▁") ? { ...t, text: "▁" + t.text } : t;
    marked = false;
    return [out];
  });
  for (const [i, token] of tokens.entries()) {
    const previous = tokens[i - 1];
    const punctuation = PUNCTUATION.test(token.text) && token.text.length === 1;
    const starts = !previous ||
      (!punctuation && (token.text.startsWith("▁") || PUNCTUATION.test(previous.text) || token.time - previous.time >= PAUSE));
    if (starts) groups.push([]);
    groups.at(-1)!.push(token);
  }
  // Long runs (Japanese has no spaces) are split at their widest gap until each is short enough to pick.
  const split = (group: Token[]): Token[][] => {
    if (group.length < 4 || group.at(-1)!.time - group[0].time <= LONGEST) return [group];
    let at = 2;
    const score = (i: number) => group[i].time - group[i - 1].time - Math.abs(i - group.length / 2) * 1e-3;
    for (let i = 3; i <= group.length - 2; i++) if (score(i) > score(at)) at = i;
    return [...split(group.slice(0, at)), ...split(group.slice(at))];
  };
  const parts = groups.flatMap(split);
  const duration = samples.length / rate;
  const cuts = parts.map((part, i) =>
    i === 0 ? 0 : quietestAt(samples, rate, parts[i - 1].at(-1)!.time + 0.04, part[0].time + 0.04));
  return parts.map((part, i) => ({
    start: cuts[i],
    end: cuts[i + 1] ?? duration,
    text: part.map((t) => t.text).join("").replaceAll("▁", " ").trim(),
  }));
}
