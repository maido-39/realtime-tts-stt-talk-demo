// SenseVoice-Small: Korean, Japanese, English, Chinese and Cantonese speech to text.
// Framework-free: the ONNX Runtime and session are passed in, so the same code runs in a browser worker
// and in Node. Features and decoding follow sherpa-onnx's SenseVoice recognizer.
import { INV_STDDEV, NEG_MEAN } from "./cmvn.ts";

export type SenseVoiceLanguage = "auto" | "ko" | "ja" | "en";
const LANGUAGE_ID: Record<SenseVoiceLanguage, number> = { auto: 0, en: 4, ja: 11, ko: 12 };
const WITH_ITN = 14;

const FRAME = 400; // 25 ms at 16 kHz
const SHIFT = 160; // 10 ms
const FFT = 512;
const MELS = 80;
const STACK = 7; // frames per model input ...
const STEP = 6; // ... advancing by this many

const mel = (hz: number) => 1127 * Math.log(1 + hz / 700);

// Triangular filters between 20 Hz and Nyquist, spaced evenly on the mel scale (as Kaldi does).
const FILTERS = (() => {
  const low = mel(20);
  const step = (mel(8000) - low) / (MELS + 1);
  return Array.from({ length: MELS }, (_, m) => {
    const left = low + m * step;
    const weights: [number, number][] = [];
    for (let bin = 0; bin < FFT / 2; bin++) {
      const at = mel((bin * 16000) / FFT);
      const w = Math.min((at - left) / step, (left + 2 * step - at) / step);
      if (w > 0) weights.push([bin, w]);
    }
    return weights;
  });
})();

const WINDOW = Float64Array.from({ length: FRAME }, (_, i) => 0.54 - 0.46 * Math.cos((2 * Math.PI * i) / (FRAME - 1)));

/** In-place radix-2 FFT. */
function fft(re: Float64Array, im: Float64Array) {
  const n = re.length;
  for (let i = 1, j = 0; i < n; i++) {
    let bit = n >> 1;
    for (; j & bit; bit >>= 1) j ^= bit;
    j ^= bit;
    if (i < j) [re[i], re[j], im[i], im[j]] = [re[j], re[i], im[j], im[i]];
  }
  for (let size = 2; size <= n; size <<= 1) {
    const angle = (-2 * Math.PI) / size;
    for (let start = 0; start < n; start += size) {
      for (let k = 0; k < size / 2; k++) {
        const cos = Math.cos(angle * k);
        const sin = Math.sin(angle * k);
        const a = start + k;
        const b = a + size / 2;
        const tr = re[b] * cos - im[b] * sin;
        const ti = re[b] * sin + im[b] * cos;
        re[b] = re[a] - tr;
        im[b] = im[a] - ti;
        re[a] += tr;
        im[a] += ti;
      }
    }
  }
}

/** 16 kHz samples in -1..1 -> stacked, normalised log-mel features. Null if too short. */
export function features(samples: Float32Array): { data: Float32Array; frames: number } | null {
  const count = samples.length < FRAME ? 0 : 1 + Math.floor((samples.length - FRAME) / SHIFT);
  if (count < STACK) return null;
  const fbank = new Float32Array(count * MELS);
  const re = new Float64Array(FFT);
  const im = new Float64Array(FFT);
  const frame = new Float64Array(FRAME);
  for (let f = 0; f < count; f++) {
    let mean = 0;
    // The model was trained on 16-bit sample values.
    for (let i = 0; i < FRAME; i++) mean += frame[i] = samples[f * SHIFT + i] * 32768;
    mean /= FRAME;
    for (let i = 0; i < FRAME; i++) frame[i] -= mean;
    for (let i = FRAME - 1; i > 0; i--) frame[i] -= 0.97 * frame[i - 1];
    frame[0] *= 1 - 0.97;
    re.fill(0);
    im.fill(0);
    for (let i = 0; i < FRAME; i++) re[i] = frame[i] * WINDOW[i];
    fft(re, im);
    for (let m = 0; m < MELS; m++) {
      let energy = 0;
      for (const [bin, w] of FILTERS[m]) energy += w * (re[bin] * re[bin] + im[bin] * im[bin]);
      fbank[f * MELS + m] = Math.log(Math.max(energy, 1.1920929e-7));
    }
  }
  const frames = 1 + Math.floor((count - STACK) / STEP);
  const width = STACK * MELS;
  const data = new Float32Array(frames * width);
  for (let t = 0; t < frames; t++) {
    data.set(fbank.subarray(t * STEP * MELS, t * STEP * MELS + width), t * width);
    for (let i = 0; i < width; i++) data[t * width + i] = (data[t * width + i] + NEG_MEAN[i]) * INV_STDDEV[i];
  }
  return { data, frames };
}

export function parseTokens(text: string): string[] {
  const tokens: string[] = [];
  for (const line of text.split("\n")) {
    const at = line.lastIndexOf(" ");
    if (at >= 0) tokens[Number(line.slice(at + 1))] = line.slice(0, at);
  }
  return tokens;
}

export interface Ort {
  Tensor: new (type: any, data: any, dims: number[]) => any;
}

/** Each token with the time it starts at, in seconds. "▁" marks the start of a word. */
export async function recognizeTokens(
  ort: Ort,
  session: any,
  tokens: string[],
  samples: Float32Array,
  language: SenseVoiceLanguage = "auto",
): Promise<{ text: string; time: number }[]> {
  const input = features(samples);
  if (!input) return [];
  const int = (value: number) => new ort.Tensor("int32", Int32Array.of(value), [1]);
  const { logits } = await session.run({
    x: new ort.Tensor("float32", input.data, [1, input.frames, STACK * MELS]),
    x_length: int(input.frames),
    language: int(LANGUAGE_ID[language]),
    text_norm: int(WITH_ITN),
  });
  // CTC: take the best token of each frame, drop repeats and blanks.
  const [, steps, size] = logits.dims;
  const scores = logits.data as Float32Array;
  const found: { text: string; time: number }[] = [];
  let previous = 0;
  for (let t = 0; t < steps; t++) {
    let best = 0;
    for (let i = 1; i < size; i++) if (scores[t * size + i] > scores[t * size + best]) best = i;
    // <|ko|>, <|NEUTRAL|> and the like describe the audio; they are not words.
    // The first four outputs belong to the prompt; each later one covers 60 ms.
    if (best && best !== previous && !tokens[best].startsWith("<|")) found.push({ text: tokens[best], time: (Math.max(0, t - 4) * STEP * SHIFT) / 16000 });
    previous = best;
  }
  return found;
}

export async function recognize(
  ort: Ort,
  session: any,
  tokens: string[],
  samples: Float32Array,
  language: SenseVoiceLanguage = "auto",
): Promise<string> {
  const found = await recognizeTokens(ort, session, tokens, samples, language);
  return found.map((t) => t.text).join("").replaceAll("▁", " ").trim();
}
