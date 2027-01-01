// Irodori-TTS v4.1 Small-MF: speaks Japanese in the voice of a reference recording (zero-shot).
// Framework-free: the ONNX Runtime and the sessions are passed in, so the same code runs in a browser
// worker and in Node. Pre- and post-processing follow Aratako/Irodori-TTS (the commit before v5), MIT.
import { Tokenizer } from "@huggingface/tokenizers";

export const SAMPLE_RATE = 48000;
const HOP = 1920; // samples per latent frame
const LATENT = 32;
const PATCH = 4; // reference frames per speaker token
const STEPS = 4; // MeanFlow
const MAX_TEXT = 256;

export interface Ort {
  Tensor: new (type: any, data: any, dims: number[]) => any;
}
export interface Sessions {
  encoder: any;
  duration: any;
  dit: any;
  decoder: any;
}

export interface Speaker {
  state: Float32Array;
  length: number;
}

export interface TextInput {
  ids: number[];
  normalized: string;
}

// ---- text ------------------------------------------------------------------

export function normalizeText(text: string): string {
  let t = text
    .replace(/\t/g, " ")
    .replace(/\[n\]/g, "")
    .replace(/　/g, " ")
    .replace(/？/g, "?")
    .replace(/！/g, "!")
    .replace(/♥/g, "♡")
    .replace(/[●◯〇]/g, "○")
    .replace(/[▼♀♂《》≪≫①②③④⑤⑥]/g, "")
    .replace(/[\u02d7\u2010-\u2012\u2043\u2212]/g, "-")
    .replace(/[\u2015\u2e3a\u2e3b]/g, "—")
    .replace(/[\u23af\u23e4\u2500\u2501]/g, "")
    .replace(/[\uff5e\u301c]/g, "ー")
    .replace(/…{3,}/g, "……");
  const pairs: Record<string, string> = { "「": "」", "『": "』", "（": "）", "【": "】", "(": ")" };
  while (t.length >= 2 && pairs[t[0]] === t[t.length - 1]) {
    let depth = 0;
    let all = true;
    for (let i = 0; i < t.length - 1; i++) {
      if (t[i] === t[0]) depth++;
      else if (t[i] === pairs[t[0]]) depth--;
      if (depth === 0) {
        all = false;
        break;
      }
    }
    if (!all) break;
    t = t.slice(1, -1);
  }
  return t.normalize("NFKC").replace(/\.\.\./g, "…").replace(/\.\./g, "…").trim();
}

export class TextEncoderInput {
  private tokenizer: Tokenizer;
  private splits: Record<string, number[]>;
  private bos: number;

  constructor(tokenizerJson: object, config: object, forcedSplits: Record<string, number[]>) {
    this.tokenizer = new Tokenizer(tokenizerJson, config);
    this.splits = forcedSplits;
    this.bos = this.tokenizer.token_to_id("<s>")!;
  }

  encode(text: string): TextInput {
    const normalized = normalizeText(text);
    const raw = this.tokenizer.encode(normalized, { add_special_tokens: false }).ids;
    const ids = [this.bos, ...raw.flatMap((id) => this.splits[id] ?? [id])].slice(0, MAX_TEXT);
    return { ids, normalized };
  }
}

// ---- duration --------------------------------------------------------------

/**
 * The most seconds that `text` plausibly needs: a kana counts 1, a kanji or a digit 2, a Latin letter 0.5,
 * each 0.19 s, plus 0.3 s for every pause mark and 0.5 s of room. The model overestimates short lines and
 * fills the extra time with made-up words (the original implementation does the same).
 */
export function longestSeconds(text: string): number {
  let units = 0;
  let pauses = 0;
  for (const c of text) {
    units += /[\p{Script=Han}\p{Nd}]/u.test(c) ? 2 : /[A-Za-z]/.test(c) ? 0.5 : /\p{L}/u.test(c) ? 1 : 0;
    if ("、。,.!?…".includes(c)) pauses++;
  }
  return 0.5 + 0.19 * units + 0.3 * pauses;
}

const EMOJI = /⏩|⏱️|⏸️|🌬️|🍭|🎛️|🎭|🎵|🐢|🐱|👂|👃|👅|👌|👏|💋|💥|💦|💪|📄|📞|📢|📣|😆|😊|😌|😎|😏|😒|😖|😟|😠|😪|😭|😮‍💨|😮|😰|😱|😲|😴|🙄|🙏|🤐|🤔|🤢|🤧|🤭|🥤|🥱|🥴|🥵|🥹|🥺|🫣|🫶|📖/g;

export function durationFeatures(text: string, tokens: number, hasSpeaker: boolean): Float32Array {
  const chars = [...text];
  const length = Math.max(chars.length, 1);
  const count = (re: RegExp) => (text.match(re) ?? []).length;
  const log1p = (value: number, cap: number) => Math.log1p(Math.min(value, cap)) / Math.log1p(cap);
  return Float32Array.of(
    Math.min(tokens, MAX_TEXT) / MAX_TEXT,
    log1p(length, 512),
    tokens / length,
    log1p(count(/[。.]/g), 8),
    log1p(count(/[、,]/g), 16),
    log1p(count(/ー/g), 8),
    log1p(count(/…/g), 8),
    log1p(count(/[！!]/g), 8),
    log1p(count(/[？?]/g), 8),
    log1p(count(EMOJI), 8),
    count(/[\u3040-\u30ff]/g) / length,
    count(/[\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff\u{20000}-\u{2fa1f}]/gu) / length,
    count(/[A-Za-z0-9]/g) / length,
    hasSpeaker ? 1 : 0,
  );
}

// ---- reference voice -------------------------------------------------------

/** Integrated loudness (ITU-R BS.1770) of mono audio at 48 kHz. */
export function loudness(audio: Float32Array): number {
  const biquad = (input: Float64Array | Float32Array, b: number[], a: number[]) => {
    const out = new Float64Array(input.length);
    let x1 = 0, x2 = 0, y1 = 0, y2 = 0;
    for (let i = 0; i < input.length; i++) {
      const x = input[i];
      const y = b[0] * x + b[1] * x1 + b[2] * x2 - a[0] * y1 - a[1] * y2;
      x2 = x1; x1 = x; y2 = y1; y1 = y;
      out[i] = y;
    }
    return out;
  };
  const shelf = biquad(audio, [1.53512485958697, -2.69169618940638, 1.19839281085285], [-1.69065929318241, 0.73248077421585]);
  const weighted = biquad(shelf, [1, -2, 1], [-1.99004745483398, 0.99007225036621]);
  const block = 0.4 * SAMPLE_RATE;
  const step = 0.1 * SAMPLE_RATE;
  const powers: number[] = [];
  for (let at = 0; at === 0 || at + block <= weighted.length; at += step) {
    const end = Math.min(at + block, weighted.length);
    let sum = 0;
    for (let i = at; i < end; i++) sum += weighted[i] * weighted[i];
    powers.push(sum / Math.max(1, end - at));
  }
  const lufs = (p: number) => -0.691 + 10 * Math.log10(p);
  const mean = (p: number[]) => p.reduce((s, v) => s + v, 0) / p.length;
  const audible = powers.filter((p) => lufs(p) > -70);
  if (!audible.length) return -Infinity;
  const gate = lufs(mean(audible)) - 10;
  return lufs(mean(audible.filter((p) => lufs(p) > gate)));
}

/** -16 LUFS, peak at most 1, reflect-padded to whole latent frames. */
export function prepareReference(audio: Float32Array): Float32Array {
  const level = loudness(audio);
  if (!Number.isFinite(level)) throw new Error("레퍼런스 음성에 소리가 없습니다.");
  let gain = 10 ** ((-16 - level) / 20);
  let peak = 0;
  for (const s of audio) peak = Math.max(peak, Math.abs(s));
  if (peak * gain > 1) gain = 1 / peak;
  const out = new Float32Array(Math.ceil(audio.length / HOP) * HOP);
  for (let i = 0; i < out.length; i++) {
    const from = i < audio.length ? i : Math.max(0, 2 * audio.length - 2 - i);
    out[i] = audio[from] * gain;
  }
  return out;
}

/** 30 s of latent frames. */
const MAX_REFERENCE_FRAMES = 750;

/**
 * One voice from one or more recordings, as upstream does it: each is normalised and encoded on its own,
 * the latents are joined in order and cut to the cap.
 */
export async function encodeSpeaker(
  ort: Ort,
  dacEncoder: any,
  speaker: any,
  recordings: Float32Array[],
  onStep: (done: number, total: number) => void = () => {},
): Promise<Speaker> {
  const latents: Float32Array[] = [];
  let frames = 0;
  for (const [i, recording] of recordings.entries()) {
    if (frames >= MAX_REFERENCE_FRAMES) break;
    onStep(i, recordings.length);
    const audio = recording.subarray(0, (MAX_REFERENCE_FRAMES - frames) * HOP);
    // A silent recording, or one under a quarter second, says nothing about the voice.
    if (audio.length < SAMPLE_RATE / 4 || !Number.isFinite(loudness(audio))) continue;
    const wav = prepareReference(audio);
    const { latent } = await dacEncoder.run({ wav: new ort.Tensor("float32", wav, [1, 1, wav.length]) });
    latents.push(Float32Array.from(latent.data as Float32Array));
    frames += latent.dims[1];
  }
  const patches = Math.floor(Math.min(frames, MAX_REFERENCE_FRAMES) / PATCH);
  if (!patches) throw new Error("레퍼런스 음성이 너무 짧거나 소리가 없습니다.");
  // Four consecutive frames become one token; the joined memory layout is already right.
  const patched = new Float32Array(patches * PATCH * LATENT);
  let at = 0;
  for (const latent of latents) {
    const part = latent.subarray(0, patched.length - at);
    patched.set(part, at);
    at += part.length;
  }
  const out = await speaker.run({
    patched: new ort.Tensor("float32", patched, [1, patches, PATCH * LATENT]),
    mask: new ort.Tensor("bool", new Uint8Array(patches).fill(1), [1, patches]),
  });
  return { state: Float32Array.from(out.speaker_state.data as Float32Array), length: out.speaker_state.dims[1] };
}

// ---- synthesis -------------------------------------------------------------

function gaussian(n: number, random: () => number): Float32Array {
  const out = new Float32Array(n);
  for (let i = 0; i < n; i += 2) {
    const r = Math.sqrt(-2 * Math.log(1 - random()));
    const a = 2 * Math.PI * random();
    out[i] = r * Math.cos(a);
    if (i + 1 < n) out[i + 1] = r * Math.sin(a);
  }
  return out;
}

/** Where the latent turns flat: the model's way of saying the speech is over. */
export function trimFrames(latent: Float32Array, frames: number): number {
  const window = 20;
  for (let i = 0; i < frames; i++) {
    let sum = 0;
    let squares = 0;
    // Frames past the end count as zeros.
    for (let j = i * LATENT; j < (i + window) * LATENT; j++) {
      const v = j < latent.length ? latent[j] : 0;
      sum += v;
      squares += v * v;
    }
    const n = window * LATENT;
    const mean = sum / n;
    if (Math.sqrt(Math.max(0, squares / n - mean * mean)) < 0.05 && Math.abs(mean) < 0.1) return i;
  }
  return frames;
}

export async function synthesize(
  ort: Ort,
  sessions: Sessions,
  text: TextInput,
  speaker: Speaker,
  onStep: (done: number, total: number, label: string) => void = () => {},
  random: () => number = Math.random,
): Promise<Float32Array> {
  const total = STEPS + 3;
  const tensor = (type: string, data: any, dims: number[]) => new ort.Tensor(type, data, dims);
  const length = text.ids.length;

  onStep(0, total, "문장 분석");
  const { text_state, caption_state } = await sessions.encoder.run({
    text_ids: tensor("int64", BigInt64Array.from(text.ids, BigInt), [1, length]),
    text_mask: tensor("bool", new Uint8Array(length).fill(1), [1, length]),
    // No caption (voice description): one masked-out token.
    caption_ids: tensor("int64", BigInt64Array.of(1n), [1, 1]),
    caption_mask: tensor("bool", new Uint8Array(1), [1, 1]),
  });
  const conditions = {
    text_state,
    text_mask: tensor("bool", new Uint8Array(length).fill(1), [1, length]),
    speaker_state: tensor("float32", speaker.state, [1, speaker.length, speaker.state.length / speaker.length]),
    speaker_mask: tensor("bool", new Uint8Array(speaker.length).fill(1), [1, speaker.length]),
    caption_state,
    caption_mask: tensor("bool", new Uint8Array(caption_state.dims[1]), [1, caption_state.dims[1]]),
  };

  onStep(1, total, "길이 예측");
  const { log_frames } = await sessions.duration.run({
    ...conditions,
    features: tensor("float32", durationFeatures(text.normalized, length, true), [1, 14]),
    has_speaker: tensor("bool", Uint8Array.of(1), [1]),
    has_caption: tensor("bool", Uint8Array.of(0), [1]),
  });
  const perSecond = SAMPLE_RATE / HOP;
  const longest = longestSeconds(text.normalized) * perSecond;
  const frames = Math.round(Math.min(30 * perSecond, Math.max(0.5 * perSecond, Math.min(longest, Math.expm1(log_frames.data[0])))));

  let x = gaussian(frames * LATENT, random);
  for (let i = 0; i < STEPS; i++) {
    onStep(2 + i, total, `음성 생성 ${i + 1}/${STEPS}`);
    const t = 1 - i / STEPS;
    const next = 1 - (i + 1) / STEPS;
    const { v } = await sessions.dit.run({
      ...conditions,
      x_t: tensor("float32", x, [1, frames, LATENT]),
      t: tensor("float32", Float32Array.of(t), [1]),
      delta_t: tensor("float32", Float32Array.of(t - next), [1]),
    });
    const velocity = v.data as Float32Array;
    x = x.map((value, j) => value + velocity[j] * (next - t));
  }

  onStep(total - 1, total, "파형 복원");
  const { audio } = await sessions.decoder.run({ latent: tensor("float32", x, [1, frames, LATENT]) });
  onStep(total, total, "완료");
  return Float32Array.from((audio.data as Float32Array).subarray(0, trimFrames(x, frames) * HOP));
}
