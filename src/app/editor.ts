// Chooses which pieces of one file of a voice preset are used. The file is split at its pauses; each piece
// can be heard, switched off, and its ends moved with buttons that stay in place.
import {
  applyKeep, decode48k, download, keptParts, keptSeconds, speechSegments, storedBytes,
  type Segment, type SenseVoiceStt, type VoiceSet,
} from "../kit/index.ts";
import { MAX_REFERENCE_SECONDS } from "../kit/audio/trim.ts";

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
const button = (id: string) => $<HTMLButtonElement>(id);
const NUDGE = 0.1;
const NONE = -2;
const ALL = -1;

/** Seconds of the whole preset that are used; files not looked at yet count with their full length. */
export const keptTotal = (set: VoiceSet) =>
  set.files.reduce((n, f) => n + keptSeconds(keptParts(f) ?? [[0, f.duration ?? 0]]), 0);

/** A 0-45 s scale with the proper range (10-30 s) marked, and what the total means. */
export function drawMeter(box: HTMLElement, total: number) {
  const scale = 45;
  box.innerHTML = '<div class="track"><i></i><i class="good"></i><i></i><b></b></div><p></p>';
  const parts = box.querySelectorAll("i");
  [10, 20, 15].forEach((s, i) => (parts[i].style.width = `${(s / scale) * 100}%`));
  box.querySelector("b")!.style.left = `calc(${(Math.min(total, scale) / scale) * 100}% - 1px)`;
  const text = box.querySelector("p")!;
  const [note, bad] =
    total < 3 ? ["너무 짧음 · 3초 넘게 남기세요", true] :
    total < 10 ? ["짧음 · 10초 넘으면 더 안정적", false] :
    total <= MAX_REFERENCE_SECONDS ? ["적정", false] :
    [`넘침 · 앞에서부터 ${MAX_REFERENCE_SECONDS}초만 씀`, true];
  text.textContent = `프리셋 전체에서 쓸 길이 ${total.toFixed(1)}초 · 적정 10~30초 · ${note}`;
  text.classList.toggle("bad", bad);
}

interface Options {
  stt: () => SenseVoiceStt;
  /** Stores the file's kept parts, length and text units. */
  saved: (set: VoiceSet, index: number) => Promise<void>;
  error: (error: unknown) => void;
}

export class Editor {
  setId?: string;
  private set?: VoiceSet;
  private index = 0;
  private audio: Float32Array = new Float32Array(0);
  private peaks: number[] = [];
  private segments: Segment[] = [];
  private texts: string[] = [];
  private selected = 0;
  private context?: AudioContext;
  private playing = NONE;
  private stt?: SenseVoiceStt;
  private options: Options;
  private opened = 0;

  constructor(options: Options) {
    this.options = options;
    button("edsm").onclick = () => this.nudge(-NUDGE, 0);
    button("edsp").onclick = () => this.nudge(NUDGE, 0);
    button("edem").onclick = () => this.nudge(0, -NUDGE);
    button("edep").onclick = () => this.nudge(0, NUDGE);
    button("edone").onclick = () => this.play(this.selected);
    button("edplay").onclick = () => this.play(ALL);
    button("edsave").onclick = () => void this.save().catch(options.error);
    button("edclose").onclick = () => this.close();
  }

  private get duration() {
    return this.audio.length / 48000;
  }

  async open(set: VoiceSet, index: number) {
    this.close();
    const mine = ++this.opened;
    const file = set.files[index];
    this.set = set;
    this.setId = set.id;
    this.index = index;
    this.audio = new Float32Array(0);
    this.segments = [];
    this.peaks = [];
    $("editor").hidden = false;
    $("edname").textContent = file.name;
    $("edstate").textContent = "파일 읽는 중";
    $("pieces").replaceChildren();
    button("edstt").style.visibility = "hidden";
    this.refresh();
    const audio = await decode48k(file.blob);
    if (mine !== this.opened) return;
    this.audio = audio;
    file.duration = this.duration;
    this.segments = file.segments?.map((s) => ({ ...s })) ?? speechSegments(audio, 48000).map(([start, end]) => ({ start, end, on: true }));
    this.texts = this.segments.map(() => "");
    this.selected = 0;
    const columns = 600;
    const size = Math.max(1, Math.floor(audio.length / columns));
    this.peaks = Array.from({ length: columns }, (_, c) => {
      let peak = 0;
      for (let i = c * size; i < Math.min(audio.length, (c + 1) * size); i++) peak = Math.max(peak, Math.abs(audio[i]));
      return peak;
    });
    $("edstate").textContent = this.segments.length ? `구간 ${this.segments.length}개` : "말소리를 찾지 못했습니다.";
    this.buildRows();
    this.refresh();
    if (!this.segments.length) return;
    // Show the words at once if the model is already here; otherwise offer to download it.
    const stt = (this.stt ??= this.options.stt());
    let missing = 0;
    for (const asset of stt.assets()) missing += asset.size - (await storedBytes(asset));
    if (mine !== this.opened) return;
    if (!missing) return this.recognise(mine);
    const load = button("edstt");
    load.style.visibility = "visible";
    load.textContent = `글자 받기 (${(missing / 1e6).toFixed(0)} MB)`;
    load.onclick = () => void this.recognise(mine).catch(this.options.error);
  }

  private async recognise(mine: number) {
    const stt = (this.stt ??= this.options.stt());
    const note = $("edstate");
    button("edstt").style.visibility = "hidden";
    await download(stt.assets(), (p) => {
      if (mine === this.opened) note.textContent = `인식 모델 ${(p.loaded / 1e6).toFixed(0)} / ${(p.total / 1e6).toFixed(0)} MB`;
    });
    note.textContent = "인식 모델 올리는 중";
    await stt.load();
    for (const [i, { start, end }] of this.segments.entries()) {
      if (mine !== this.opened) return;
      note.textContent = `받아쓰는 중 ${i + 1} / ${this.segments.length}`;
      // 16 kHz for the recogniser: the mean of each three samples.
      const part = this.audio.subarray(Math.round(start * 48000), Math.round(Math.min(end, start + 19) * 48000));
      const low = new Float32Array(Math.floor(part.length / 3));
      for (let j = 0; j < low.length; j++) low[j] = (part[3 * j] + part[3 * j + 1] + part[3 * j + 2]) / 3;
      const words = await stt.recognize(low);
      if (mine !== this.opened) return;
      this.texts[i] = words;
      this.refresh();
    }
    note.textContent = `구간 ${this.segments.length}개`;
  }

  private buildRows() {
    $("pieces").replaceChildren(
      ...this.segments.map((segment, i) => {
        const row = document.createElement("li");
        const use = document.createElement("input");
        use.type = "checkbox";
        use.checked = segment.on;
        use.setAttribute("aria-label", `${i + 1}번 구간 쓰기`);
        use.onchange = () => {
          this.segments[i].on = use.checked;
          this.selected = i;
          this.refresh();
        };
        const listen = document.createElement("button");
        listen.type = "button";
        listen.onclick = () => {
          this.selected = i;
          this.refresh();
          this.play(i);
        };
        row.onclick = (e) => {
          if (e.target instanceof HTMLButtonElement || e.target instanceof HTMLInputElement) return;
          this.selected = i;
          this.refresh();
        };
        row.append(use, listen, document.createElement("span"));
        return row;
      }),
    );
  }

  /** Puts the current state into the elements that are already there. */
  private refresh() {
    [...$("pieces").children].forEach((row, i) => {
      const { start, end, on } = this.segments[i];
      row.classList.toggle("selected", i === this.selected);
      row.classList.toggle("off", !on);
      row.querySelector("button")!.textContent = this.playing === i ? "■" : "▶";
      row.querySelector("span")!.textContent = `${i + 1}. ${start.toFixed(1)}–${end.toFixed(1)}초 (${(end - start).toFixed(1)}초) ${this.texts[i]}`;
    });
    const chosen = this.segments[this.selected];
    $("edsel").textContent = chosen ? `고른 구간 ${this.selected + 1}번 · ${chosen.start.toFixed(2)}–${chosen.end.toFixed(2)}초` : "";
    for (const id of ["edsm", "edsp", "edem", "edep", "edone", "edplay", "edsave"]) button(id).disabled = !chosen;
    button("edone").textContent = this.playing >= 0 ? "정지" : "구간 듣기";
    button("edplay").textContent = this.playing === ALL ? "정지" : "쓸 것 모두 듣기";
    const others = this.set!.files.reduce((n, f, i) => n + (i === this.index ? 0 : keptSeconds(keptParts(f) ?? [[0, f.duration ?? 0]])), 0);
    drawMeter($("edmeter"), others + this.segments.reduce((n, s) => n + (s.on ? s.end - s.start : 0), 0));
    this.draw();
  }

  private draw() {
    const canvas = $<HTMLCanvasElement>("wave");
    canvas.width = canvas.clientWidth * devicePixelRatio || 600;
    const g = canvas.getContext("2d")!;
    const { width, height } = canvas;
    const x = (t: number) => (t / this.duration) * width;
    const chosen = this.segments[this.selected];
    if (chosen) {
      g.fillStyle = "rgba(23,70,199,.25)";
      g.fillRect(x(chosen.start), 0, x(chosen.end) - x(chosen.start), height);
    }
    const ink = getComputedStyle(canvas).color;
    const top = Math.max(0.01, ...this.peaks);
    this.peaks.forEach((peak, c) => {
      const t = ((c + 0.5) / this.peaks.length) * this.duration;
      g.fillStyle = this.segments.some((s) => s.on && t >= s.start && t <= s.end) ? ink : "rgba(128,128,128,.35)";
      const h = Math.max(1, (peak / top) * (height - 4));
      g.fillRect((c / this.peaks.length) * width, (height - h) / 2, Math.max(1, width / this.peaks.length - 0.5), h);
    });
  }

  private nudge(start: number, end: number) {
    const segment = this.segments[this.selected];
    if (!segment) return;
    segment.start = Math.max(0, Math.min(segment.start + start, segment.end - NUDGE));
    segment.end = Math.min(this.duration, Math.max(segment.end + end, segment.start + NUDGE));
    this.stop();
    this.refresh();
  }

  /** Plays piece `what`, or every used piece; pressing again stops. */
  private play(what: number) {
    const was = this.playing;
    this.stop();
    if (was === what) return this.refresh();
    const chosen = what === ALL ? this.segments.filter((s) => s.on) : [this.segments[what]];
    const part = applyKeep(this.audio, 48000, chosen.map((s) => [s.start, s.end]));
    if (!part.length) return;
    const context = (this.context = new AudioContext({ sampleRate: 48000 }));
    const buffer = context.createBuffer(1, part.length, 48000);
    buffer.getChannelData(0).set(part);
    const source = context.createBufferSource();
    source.buffer = buffer;
    source.connect(context.destination);
    source.onended = () => {
      if (this.context !== context) return;
      this.stop();
      this.refresh();
    };
    this.playing = what;
    source.start();
    this.refresh();
  }

  private stop() {
    void this.context?.close();
    this.context = undefined;
    this.playing = NONE;
  }

  private async save() {
    const set = this.set!;
    if (!this.segments.some((s) => s.on)) throw new Error("쓸 구간을 하나 이상 켜 주세요.");
    set.files[this.index].segments = this.segments.map((s) => ({ ...s }));
    delete set.voice; // analysed again from the used pieces at the next load
    await this.options.saved(set, this.index);
    $("edstate").textContent = "저장했습니다.";
  }

  close() {
    this.stop();
    this.opened++;
    this.setId = undefined;
    $("editor").hidden = true;
  }
}
