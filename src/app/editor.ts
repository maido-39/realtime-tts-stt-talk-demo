// Cuts one file of a voice preset: drag on the waveform, or switch text units off. The file is not changed;
// only the list of parts to use is saved.
import {
  addRange, decode48k, download, keptSeconds, keptShare, MAX_REFERENCE_SECONDS, onlyRange, removeRange, storedBytes, textUnits,
  applyKeep, type Range, type SenseVoiceStt, type VoiceSet,
} from "../kit/index.ts";

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;

/** Seconds of the whole preset that are kept; files not opened yet count with their full length. */
export const keptTotal = (set: VoiceSet) =>
  set.files.reduce((n, f) => n + keptSeconds(f.keep ?? [[0, f.duration ?? 0]]), 0);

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
  private keep: Range[] = [];
  private selection?: Range;
  private playing?: { context: AudioContext; stop: () => void };
  private stt?: SenseVoiceStt;
  private options: Options;
  private opened = 0;

  constructor(options: Options) {
    this.options = options;
    const canvas = $<HTMLCanvasElement>("wave");
    const time = (e: PointerEvent) => {
      const box = canvas.getBoundingClientRect();
      return Math.max(0, Math.min(1, (e.clientX - box.left) / box.width)) * this.duration;
    };
    let from: number | undefined;
    canvas.onpointerdown = (e) => {
      canvas.setPointerCapture(e.pointerId);
      from = time(e);
      this.selection = undefined;
      this.draw();
    };
    canvas.onpointermove = (e) => {
      if (from === undefined) return;
      const to = time(e);
      this.selection = Math.abs(to - from) > 0.05 ? [Math.min(from, to), Math.max(from, to)] : undefined;
      this.draw();
    };
    canvas.onpointerup = canvas.onpointercancel = () => (from = undefined);
    $("edplay").onclick = () => this.play();
    $("edkeep").onclick = () => this.selection && this.change(onlyRange(this.keep, ...this.selection));
    $("edcut").onclick = () => this.selection && this.change(removeRange(this.keep, ...this.selection));
    $("edall").onclick = () => this.change([[0, this.duration]]);
    $("edsave").onclick = () => void this.save().catch(options.error);
    $("edclose").onclick = () => this.close();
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
    $("editor").hidden = false;
    $("edname").textContent = file.name;
    $("edstate").textContent = "파일 읽는 중";
    $("units").replaceChildren();
    $("edstt").hidden = true;
    const audio = await decode48k(file.blob);
    if (mine !== this.opened) return;
    this.audio = audio;
    file.duration = this.duration;
    this.keep = file.keep ?? [[0, this.duration]];
    const columns = 600;
    const size = Math.max(1, Math.floor(audio.length / columns));
    this.peaks = Array.from({ length: columns }, (_, c) => {
      let peak = 0;
      for (let i = c * size; i < Math.min(audio.length, (c + 1) * size); i++) peak = Math.max(peak, Math.abs(audio[i]));
      return peak;
    });
    $("edstate").textContent = "";
    this.draw();
    $("editor").scrollIntoView({ block: "nearest" });
    if (file.units) return this.showUnits();
    // Recognise at once if the model is already here; otherwise ask before downloading it.
    const stt = (this.stt ??= this.options.stt());
    let missing = 0;
    for (const asset of stt.assets()) missing += asset.size - (await storedBytes(asset));
    if (mine !== this.opened) return;
    if (!missing) return this.recognise(mine);
    const load = $<HTMLButtonElement>("edstt");
    load.hidden = false;
    load.textContent = `글자로 자르기: 인식 모델 받기 (${(missing / 1e6).toFixed(0)} MB)`;
    load.onclick = () => void this.recognise(mine).catch(this.options.error);
  }

  private async recognise(mine: number) {
    const file = this.set!.files[this.index];
    const stt = (this.stt ??= this.options.stt());
    const bar = $<HTMLProgressElement>("edbar");
    const note = $("edstate");
    $("edstt").hidden = true;
    bar.hidden = false;
    try {
      await download(stt.assets(), (p) => {
        bar.value = p.loaded / p.total;
        note.textContent = `인식 모델 ${(p.loaded / 1e6).toFixed(0)} / ${(p.total / 1e6).toFixed(0)} MB`;
      });
      const started = performance.now();
      bar.removeAttribute("value");
      note.textContent = "인식 모델 올리는 중";
      await stt.load();
      // 16 kHz for the recogniser: the mean of each three samples.
      const low = new Float32Array(Math.floor(this.audio.length / 3));
      for (let i = 0; i < low.length; i++) low[i] = (this.audio[3 * i] + this.audio[3 * i + 1] + this.audio[3 * i + 2]) / 3;
      const audio = this.audio;
      const tokens = await stt.timedTokens(low, (done, total) => {
        bar.value = done / total;
        note.textContent = `받아쓰는 중 ${done.toFixed(0)} / ${total.toFixed(0)}초`;
      });
      if (mine !== this.opened) return;
      file.units = textUnits(tokens, audio, 48000);
      note.textContent = `글자 ${file.units.length}묶음 · ${((performance.now() - started) / 1000).toFixed(1)}초 걸림 · 묶음을 누르면 빼거나 되살립니다`;
      this.showUnits();
    } finally {
      // A newer file may be using the bar by now.
      if (mine === this.opened) bar.hidden = true;
    }
  }

  private showUnits() {
    const units = this.set!.files[this.index].units!;
    if (!units.length) $("edstate").textContent = "말소리를 알아듣지 못했습니다. 파형을 끌어서 고르세요.";
    $("units").replaceChildren(
      ...units.map((unit) => {
        const button = document.createElement("button");
        button.type = "button";
        button.textContent = unit.text || "…";
        button.title = `${unit.start.toFixed(2)}–${unit.end.toFixed(2)}초`;
        button.classList.toggle("off", keptShare(this.keep, unit.start, unit.end) < 0.5);
        button.onclick = () => {
          const on = keptShare(this.keep, unit.start, unit.end) >= 0.5;
          this.selection = [unit.start, unit.end];
          this.change((on ? removeRange : addRange)(this.keep, unit.start, unit.end));
        };
        return button;
      }),
    );
  }

  private change(keep: Range[]) {
    this.keep = keep;
    this.draw();
    if (this.set!.files[this.index].units) this.showUnits();
  }

  private draw() {
    const canvas = $<HTMLCanvasElement>("wave");
    canvas.width = canvas.clientWidth * devicePixelRatio || 600;
    const g = canvas.getContext("2d")!;
    const { width, height } = canvas;
    const x = (t: number) => (t / this.duration) * width;
    const ink = getComputedStyle(canvas).color;
    if (this.selection) {
      g.fillStyle = "rgba(23,70,199,.25)";
      g.fillRect(x(this.selection[0]), 0, x(this.selection[1]) - x(this.selection[0]), height);
    }
    const top = Math.max(0.01, ...this.peaks);
    this.peaks.forEach((peak, c) => {
      const t = ((c + 0.5) / this.peaks.length) * this.duration;
      const kept = this.keep.some(([a, b]) => t >= a && t <= b);
      g.fillStyle = kept ? ink : "rgba(128,128,128,.35)";
      const h = Math.max(1, (peak / top) * (height - 4));
      g.fillRect((c / this.peaks.length) * width, (height - h) / 2, Math.max(1, width / this.peaks.length - 0.5), h);
    });
    const selected = this.selection ? `고른 구간 ${this.selection[0].toFixed(2)}–${this.selection[1].toFixed(2)}초 (${(this.selection[1] - this.selection[0]).toFixed(2)}초) · ` : "";
    $("edsel").textContent = `${selected}이 파일에서 남김 ${keptSeconds(this.keep).toFixed(1)} / ${this.duration.toFixed(1)}초`;
    for (const id of ["edkeep", "edcut"]) $<HTMLButtonElement>(id).disabled = !this.selection;
    const others = this.set!.files.reduce((n, f, i) => n + (i === this.index ? 0 : keptSeconds(f.keep ?? [[0, f.duration ?? 0]])), 0);
    drawMeter($("edmeter"), others + keptSeconds(this.keep));
  }

  /** The selection, or else everything that is kept. */
  private play() {
    if (this.playing) return this.stop();
    const part = applyKeep(this.audio, 48000, this.selection ? [this.selection] : this.keep);
    if (!part.length) return;
    const context = new AudioContext({ sampleRate: 48000 });
    const buffer = context.createBuffer(1, part.length, 48000);
    buffer.getChannelData(0).set(part);
    const source = context.createBufferSource();
    source.buffer = buffer;
    source.connect(context.destination);
    const button = $("edplay");
    const started = context.currentTime;
    const timer = setInterval(() => (button.textContent = `멈춤 ${(context.currentTime - started).toFixed(1)}/${(part.length / 48000).toFixed(1)}초`), 100);
    this.playing = {
      context,
      stop: () => {
        clearInterval(timer);
        button.textContent = "재생";
        void context.close();
      },
    };
    source.onended = () => this.playing?.context === context && this.stop();
    source.start();
  }

  private stop() {
    this.playing?.stop();
    this.playing = undefined;
  }

  private async save() {
    const set = this.set!;
    const file = set.files[this.index];
    if (!keptSeconds(this.keep)) throw new Error("남긴 구간이 없습니다.");
    const whole = this.keep.length === 1 && this.keep[0][0] < 0.01 && this.keep[0][1] > this.duration - 0.01;
    file.keep = whole ? undefined : this.keep;
    delete set.voice; // analysed again from the kept parts at the next load
    await this.options.saved(set, this.index);
    $("edstate").textContent = "저장했습니다.";
  }

  close() {
    this.stop();
    this.opened++;
    this.selection = undefined;
    this.setId = undefined;
    $("editor").hidden = true;
    $("edbar").hidden = true;
  }
}
