import {
  ChibiLlm, ChibiStt, ChibiTts, Conversation, IrodoriTts, listVoiceSets, saveVoiceSet, updateVoiceSet, deleteVoiceSet, type VoiceSet, type EncodedVoice, decode48k, keptSeconds, keptParts, KoyoriTts, SenseVoiceStt, TransformersLlm, clearStored, detectGpu, download, storedBytes, transcribeFile,
  type Asset, type Engine, type LlmEngine, type State, type SttEngine, type Timings, type TtsEngine,
} from "../kit/index.ts";
import { drawMeter, Editor, keptTotal } from "./editor.ts";

declare const __SIZES__: { ortMjs: number; ortWasm: number; koyori: number };

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
const input = (id: string) => $<HTMLInputElement>(id);
const button = (id: string) => $<HTMLButtonElement>(id);
const llmSelect = $<HTMLSelectElement>("llm");
const ttsSelect = $<HTMLSelectElement>("tts");
const sttSelect = $<HTMLSelectElement>("stt");
const promptBox = $<HTMLTextAreaElement>("prompt");
const log = $("log");

const asset = (path: string) => new URL(path, document.baseURI).href;
const ort = { ortBase: asset("vendor/ort/"), ortSizes: { mjs: __SIZES__.ortMjs, wasm: __SIZES__.ortWasm } };

// Revisions are pinned so the demo does not change under your feet; sizes are those of that revision.
const LLMS: Record<string, () => LlmEngine | undefined> = {
  "lfm-1.2b": () => new TransformersLlm({
    model: "LiquidAI/LFM2.5-1.2B-JP-202606-ONNX", revision: "01b5a0a33d22253d5ee52b367d2375eeb113b7cd", ...ort,
    files: {
      "config.json": 1412, "generation_config.json": 131, "chat_template.jinja": 1296,
      "tokenizer.json": 4733020, "tokenizer_config.json": 1897,
      "onnx/model_q4f16.onnx": 129098, "onnx/model_q4f16.onnx_data": 744091648,
      "onnx/model_q4.onnx": 173643, "onnx/model_q4.onnx_data": 833871872,
    },
  }),
  "lfm-350m": () => new TransformersLlm({
    model: "LiquidAI/LFM2.5-350M-ONNX", revision: "d11593fd9eb408e322667926656598896c2d5ff9", ...ort,
    files: {
      "config.json": 1443, "generation_config.json": 136, "chat_template.jinja": 2553,
      "tokenizer.json": 3297793, "tokenizer_config.json": 3269,
      "onnx/model_q4f16.onnx": 182827, "onnx/model_q4f16.onnx_data": 254965760,
      "onnx/model_q4.onnx": 183442, "onnx/model_q4.onnx_data": 293629952,
    },
  }),
  chibi: () => new ChibiLlm(),
  none: () => undefined,
};
const params = new URLSearchParams(location.search);
const makeStt = (): SttEngine =>
  sttSelect.value === "chibi" ? new ChibiStt() : new SenseVoiceStt({ ...ort, language: sttSelect.value === "sv-ko" ? "ko" : "auto" });
// Voices in one list: the built-in ones, the saved presets ("preset:<id>"), and "irodori" to make a new preset.
const usesIrodori = () => ttsSelect.value === "irodori" || ttsSelect.value.startsWith("preset:");
const makeTts = (): TtsEngine =>
  // ?ep=wasm is for testing on machines without a GPU.
  usesIrodori() ? new IrodoriTts({ ...ort, ep: params.get("ep") === "wasm" ? "wasm" : "webgpu" }) :
  ttsSelect.value === "chibi" ? new ChibiTts() : new KoyoriTts(asset("vendor/koyori/koyori-core.js"), __SIZES__.koyori);

const ASSISTANT = "あなたは親しい話し相手です。相手が韓国語で話しても、必ず日本語の話し言葉で、一文か二文で短く答えてください。記号、絵文字、箇条書きは使わないでください。";
const CHARACTER = "あなたは「こより」。明るくて聞き上手な女の子。タメ口で短く話す。";

const mb = (bytes: number) => (bytes < 1e6 ? `${(bytes / 1e3).toFixed(0)} KB` : `${(bytes / 1e6).toFixed(bytes < 1e8 ? 1 : 0)} MB`);
const seconds = (ms: number) => `${(ms / 1000).toFixed(1)}초`;

function showError(error: unknown) {
  const box = $("error");
  box.textContent = error instanceof Error ? error.message : String(error);
  box.hidden = false;
  errors.push(box.textContent);
  console.error(error);
}
addEventListener("unhandledrejection", (e) => showError(e.reason));

// ---- setup screen ----------------------------------------------------------

interface Step { title: string; engine: Engine; assets: Asset[] }
let hasGpu = false;
let plan: Step[] = [];

const ready = (async () => {
  const gpu = await detectGpu().catch(() => ({ device: "wasm" as const, dtype: "q4" as const }));
  hasGpu = gpu.device === "webgpu";
  $("env").textContent = hasGpu ? `GPU 사용 가능 (WebGPU, ${gpu.dtype})` : "GPU 사용 불가 (WebGPU 없음) · CPU로 실행";
  llmSelect.value = params.get("llm") ?? localStorage.getItem("talk:llm") ?? (hasGpu ? "lfm-1.2b" : "chibi");
  sttSelect.value = params.get("stt") ?? localStorage.getItem("talk:stt") ?? "sv";
  if (!sttSelect.value) sttSelect.value = "sv";
  // The LFM2.5 models use operators that only exist on WebGPU, so without it they cannot even be opened.
  for (const option of llmSelect.options) option.disabled = !hasGpu && option.value.startsWith("lfm");
  if (!llmSelect.value || llmSelect.selectedOptions[0].disabled) llmSelect.value = "chibi";
  // The voice chosen last time, presets included, is chosen again.
  await showVoices(params.get("tts") ?? localStorage.getItem("talk:tts") ?? "koyori");
  await makePlan();
})();

// ---- voices ----------------------------------------------------------------

let sets: VoiceSet[] = [];
const chosenSet = () => sets.find((s) => `preset:${s.id}` === ttsSelect.value);

async function showVoices(select: string) {
  sets = (await listVoiceSets().catch(() => [])).sort((a, b) => a.name.localeCompare(b.name));
  const group = (label: string, options: HTMLOptionElement[]) => {
    const element = document.createElement("optgroup");
    element.label = label;
    element.append(...options);
    return element;
  };
  const canRun = hasGpu || params.get("ep") === "wasm";
  const presets = sets.map((s) => new Option(`${s.name} (파일 ${s.files.length}개)`, `preset:${s.id}`));
  presets.push(new Option("+ 파일로 새 프리셋 만들기", "irodori"));
  for (const option of presets) option.disabled = !canRun;
  ttsSelect.replaceChildren(
    group("내장 목소리", [new Option("Koyori-TTS Nano", "koyori"), new Option("chibi-tts", "chibi")]),
    group(canRun ? "내 프리셋 (Irodori, 1.8 GB)" : "내 프리셋 (Irodori, WebGPU 필요)", presets),
  );
  ttsSelect.value = select;
  if (!ttsSelect.value || ttsSelect.selectedOptions[0].disabled) ttsSelect.value = "koyori";
}

/** Shows what belongs to the chosen voice; a preset must exist before Irodori can load. */
function checkVoice() {
  const set = chosenSet();
  $("newpreset").hidden = ttsSelect.value !== "irodori";
  $("preset").hidden = !set;
  button("load").disabled = ttsSelect.value === "irodori";
  showFiles(set);
}

/** The preset's files, each with its editor button, and how much of them will be used. */
function showFiles(set: VoiceSet | undefined) {
  $("setfiles").replaceChildren(
    ...(set?.files ?? []).map((f, i) => {
      const item = document.createElement("li");
      const edit = document.createElement("button");
      edit.type = "button";
      edit.textContent = "자르기";
      edit.onclick = () => void editor.open(set!, i).catch(showError);
      const length = f.duration === undefined ? "" : ` · ${keptSeconds(keptParts(f) ?? [[0, f.duration]]).toFixed(1)}/${f.duration.toFixed(1)}초`;
      item.append(`${f.name} · ${mb(f.blob.size)}${length} `, edit);
      return item;
    }),
  );
  if (editor.setId !== set?.id) editor.close();
  if (!set) return;
  drawMeter($("setmeter"), keptTotal(set));
  // Lengths not known yet are read once and kept with the preset.
  const unknown = set.files.filter((f) => f.duration === undefined);
  if (!unknown.length) return;
  void (async () => {
    for (const file of unknown) file.duration = await decode48k(file.blob).then((a) => a.length / 48000, () => 0);
    await updateVoiceSet(set.id, (stored) => unknown.forEach((f) => (stored.files[set.files.indexOf(f)].duration = f.duration)));
    if (chosenSet()?.id === set.id) showFiles(chosenSet());
  })();
}

const editor = new Editor({
  stt: () => new SenseVoiceStt({ ...ort, language: "auto" }),
  async saved(set, index) {
    const { segments, duration } = set.files[index];
    await updateVoiceSet(set.id, (stored) => {
      Object.assign(stored.files[index], { segments, duration });
      delete stored.voice; // analysed again from the kept parts at the next load
    });
    await showVoices(`preset:${set.id}`);
    checkVoice();
  },
  error: showError,
});
const picked = (id: string) => [...(input(id).files ?? [])].map((f) => ({ name: f.name, blob: f }));
async function savePreset(set: VoiceSet) {
  await saveVoiceSet(set);
  localStorage.setItem("talk:tts", `preset:${set.id}`); // chosen again at the next visit
  await showVoices(`preset:${set.id}`);
  await makePlan();
}
input("ref").onchange = async () => {
  const files = picked("ref");
  if (!files.length) return;
  const name = input("setname").value.trim() || files[0].name.replace(/\.[^.]+$/, "");
  await savePreset({ id: crypto.randomUUID(), name, files }).catch(showError);
  input("ref").value = input("setname").value = "";
  const saved = chosenSet();
  if (saved) await editor.open(saved, 0).catch(showError);
};
input("refadd").onchange = async () => {
  const set = chosenSet();
  if (!set) return;
  const files = picked("refadd");
  await savePreset({ id: set.id, name: set.name, files: [...set.files, ...files] }).catch(showError);
  const saved = chosenSet();
  if (saved && files.length) await editor.open(saved, set.files.length).catch(showError);
  input("refadd").value = "";
};
button("setdelete").onclick = async () => {
  const set = chosenSet();
  if (!set || !confirm(`"${set.name}" 프리셋과 그 안의 파일 ${set.files.length}개를 지울까요?`)) return;
  await deleteVoiceSet(set.id).catch(showError);
  await showVoices("koyori");
  await makePlan();
};

/** Analyses a preset's files the first time, and uses the saved result afterwards. */
async function applyPreset(tts: IrodoriTts, set: VoiceSet, onStatus: (note: string) => void) {
  if (set.voice) return tts.useVoice(set.voice);
  const voice: EncodedVoice = await tts.setReference(set.files, onStatus);
  set.voice = voice;
  await updateVoiceSet(set.id, (stored) => (stored.voice = voice));
}

async function makePlan() {
  checkVoice();
  const engines: [string, Engine | undefined][] = [
    ["음성 인식", makeStt()],
    ["대답 생성", LLMS[llmSelect.value]()],
    ["음성 합성", makeTts()],
  ];
  plan = [];
  for (const [title, engine] of engines) {
    if (!engine) continue;
    if (engine instanceof TransformersLlm) await engine.detect();
    plan.push({ title, engine, assets: engine.assets() });
  }
  const warning = $("warning");
  const notes = [
    !hasGpu && "이 브라우저는 WebGPU를 지원하지 않아 LFM2.5와 Irodori는 고를 수 없습니다. 안드로이드라면 최신 Chrome에서 열어 주세요.",
    llmSelect.value === "chibi" && sttSelect.value !== "chibi" &&
      "chibi-llm은 일본어 전용입니다. 한국어도 받아쓰기는 되지만 대답은 말뜻과 맞지 않습니다. 한국어로 대화하려면 LFM2.5(WebGPU 필요)를 고르세요.",
  ].filter(Boolean);
  warning.hidden = !notes.length;
  warning.textContent = notes.join(" ");

  const rows = await Promise.all(plan.map(async ({ title, assets }) => {
    const total = assets.reduce((n, a) => n + a.size, 0);
    let have = 0;
    for (const a of assets) have += await storedBytes(a);
    const row = document.createElement("tr");
    for (const text of [title, mb(total), have === total ? "저장됨" : have ? `${mb(total - have)} 남음` : "받기 전"]) {
      row.insertCell().textContent = text;
    }
    return { row, missing: total - have };
  }));
  $("plan").querySelector("tbody")!.replaceChildren(...rows.map((r) => r.row));
  const missing = rows.reduce((n, r) => n + r.missing, 0);
  button("load").textContent = missing ? `${mb(missing)} 내려받고 시작` : "불러오기";
  void showStorage();
}

async function showStorage() {
  const estimate = await navigator.storage?.estimate?.().catch(() => undefined);
  $("stored").textContent = estimate?.quota
    ? `이 사이트가 쓰는 저장 공간 ${mb(estimate.usage ?? 0)} (한도 ${mb(estimate.quota)})`
    : "저장 공간 정보를 알 수 없음";
}

sttSelect.onchange = llmSelect.onchange = ttsSelect.onchange = () => void makePlan().catch(showError);
button("wipe").onclick = async () => {
  button("wipe").disabled = true;
  $("stored").textContent = "삭제 중";
  await clearStored();
  await makePlan();
  button("wipe").disabled = false;
};

let abort: AbortController | undefined;
button("cancel").onclick = () => abort?.abort(new DOMException("취소했습니다. 받은 부분은 남아 있어 이어서 받습니다.", "AbortError"));

button("load").onclick = async () => {
  await ready;
  const lock = (on: boolean) => (button("load").disabled = button("wipe").disabled = sttSelect.disabled = llmSelect.disabled = ttsSelect.disabled = on);
  lock(true);
  $("error").hidden = true;
  $("overall").hidden = false;
  button("cancel").hidden = false;
  localStorage.setItem("talk:stt", sttSelect.value);
  localStorage.setItem("talk:llm", llmSelect.value);
  localStorage.setItem("talk:tts", ttsSelect.value);
  // Not awaited: Firefox shows a permission prompt and the promise waits for the answer.
  void navigator.storage?.persist?.().catch(() => {});

  const bar = $<HTMLProgressElement>("bar");
  const rows = [...$("plan").querySelectorAll("tbody tr")] as HTMLTableRowElement[];
  const status = (i: number, text: string) => (rows[i].cells[2].textContent = text);
  abort = new AbortController();
  let ticker = 0;
  try {
    // 1. every file, with one byte count for all of them
    const all = plan.flatMap((s) => s.assets);
    const ends: number[] = [];
    plan.reduce((sum, step) => (ends.push(sum + step.assets.reduce((n, a) => n + a.size, 0)), ends.at(-1)!), 0);
    // Each step is downloaded on its own so its row can report its own bytes.
    const grand = all.reduce((n, a) => n + a.size, 0);
    let before = 0;
    for (const [i, step] of plan.entries()) {
      const size = ends[i] - (ends[i - 1] ?? 0);
      await download(step.assets, (p) => {
        bar.value = (before + p.loaded) / grand;
        status(i, p.loaded === p.total ? "저장됨" : `받는 중 ${Math.floor((p.loaded / p.total) * 100)}%`);
        const left = grand - before - p.loaded;
        const eta = p.bytesPerSecond > 0 ? ` · 남은 시간 약 ${Math.ceil(left / p.bytesPerSecond)}초` : "";
        $("bytes").textContent = p.retry
          ? `${p.file}: ${p.retry}`
          : `${mb(before + p.loaded)} / ${mb(grand)} (${Math.floor(bar.value * 100)}%) · ${mb(p.bytesPerSecond)}/s${eta}\n${p.file}`;
      }, abort.signal);
      before += size;
    }
    button("cancel").hidden = true;

    // 2. initialise one engine at a time, with the elapsed time of the running step
    for (const [i, { engine, title }] of plan.entries()) {
      const started = performance.now();
      let note = "초기화";
      const show = () => {
        status(i, `${note} ${seconds(performance.now() - started)}`);
        $("bytes").textContent = `초기화 ${i + 1}/${plan.length}: ${title}`;
      };
      bar.value = i / plan.length;
      show();
      ticker = window.setInterval(show, 100);
      await engine.load((n) => (note = n));
      if (engine instanceof IrodoriTts) await applyPreset(engine, chosenSet()!, (n) => (note = n));
      clearInterval(ticker);
      status(i, `준비됨 (${seconds(performance.now() - started)})`);
    }
    bar.value = 1;
    openTalk();
  } catch (error) {
    clearInterval(ticker);
    plan.forEach((s) => s.engine.dispose());
    showError(error);
    lock(false);
    button("cancel").hidden = true;
    await makePlan().catch(showError);
  }
};

// ---- conversation screen ---------------------------------------------------

const STATES: Record<State, string> = {
  off: "마이크 꺼짐", listening: "말을 기다리는 중", hearing: "듣는 중", thinking: "처리 중", speaking: "대답하는 중",
};

let conversation: Conversation;
let micOn = false;
let state: State = "off";
let level = 0;
let timings: Timings = {};
let wakeLock: { release(): Promise<void> } | undefined;

async function keepAwake(on: boolean) {
  try {
    if (on) wakeLock = await (navigator as any).wakeLock?.request("screen");
    else await wakeLock?.release();
  } catch { /* not fatal */ }
}

function line(who: "user" | "assistant" | "read", text: string, partial = false) {
  let last = log.lastElementChild as HTMLLIElement | null;
  const reuse = last?.dataset.who === who && (who === "assistant" || last.classList.contains("partial"));
  if (!reuse) {
    last = log.appendChild(document.createElement("li"));
    last.dataset.who = who;
    last.innerHTML = '<span></span><p lang="ja"></p>';
    last.firstElementChild!.textContent = who === "user" ? "나" : who === "read" ? "읽기" : "상대";
  }
  last!.classList.toggle("partial", partial);
  last!.querySelector("p")!.textContent = text;
  log.scrollTop = log.scrollHeight;
}

const sttOptions = () => ({
  fillers: input("fillers").checked,
  words: input("words").value.split(/[,、]/).map((w) => w.trim()).filter(Boolean),
});

// What "기록 복사" puts on the clipboard; nothing is sent anywhere.
const turns: { at: string; user: string; reply: string; timings?: Timings }[] = [];
const errors: string[] = [];

async function copyText(text: string, button: HTMLButtonElement) {
  const label = button.textContent;
  try {
    await navigator.clipboard.writeText(text);
    button.textContent = "복사됨";
    setTimeout(() => (button.textContent = label), 1500);
  } catch {
    $<HTMLTextAreaElement>("dump").hidden = false;
    $<HTMLTextAreaElement>("dump").value = text;
    $<HTMLTextAreaElement>("dump").select();
  }
}

function openTalk() {
  for (const el of document.querySelectorAll<HTMLElement>(".chibionly")) el.hidden = sttSelect.value !== "chibi";
  const [stt, llm, tts] = [
    plan[0].engine as SttEngine,
    plan.find((s) => s.title === "대답 생성")?.engine as LlmEngine | undefined,
    plan.at(-1)!.engine as TtsEngine,
  ];
  promptBox.value = llmSelect.value === "chibi" ? CHARACTER : ASSISTANT;
  conversation = new Conversation({
    stt, llm, tts,
    get systemPrompt() { return promptBox.value; },
    bargeIn: () => input("barge").checked,
    sttOptions,
    events: {
      state: (s) => ($("state").textContent = STATES[(state = s)]),
      level: (v) => (level = v),
      partial: (text) => line("user", text, true),
      user: (text) => {
        timings = {};
        turns.push({ at: new Date().toISOString(), user: text, reply: "" });
        line("user", text);
      },
      reply: (text) => {
        if (turns.length) turns.at(-1)!.reply = text;
        line("assistant", text);
      },
      readOut: (text) => {
        timings = {};
        line("read", text);
      },
      timings: (t) => {
        timings = t;
        if (turns.length) turns.at(-1)!.timings = { ...t };
        const last = log.querySelector('li[data-who="assistant"]:last-child');
        if (!last || t.total === undefined) return;
        const small = last.querySelector("small") ?? last.appendChild(document.createElement("small"));
        small.textContent = `말끝에서 첫 소리까지 ${seconds(t.total)}`;
      },
      error: showError,
    },
  });
  const llmName = llmSelect.selectedOptions[0].text.split(" —")[0];
  $("env").textContent = `${llm ? llmName : "LLM 없음"} · ${llm instanceof TransformersLlm && llm.info?.device === "webgpu" ? "GPU" : "CPU"}`;

  let fileAbort: AbortController | undefined;
  input("file").onchange = async () => {
    const file = input("file").files?.[0];
    if (!file) return;
    const bar = $<HTMLProgressElement>("filebar");
    const note = $("filestate");
    const out = $<HTMLTextAreaElement>("transcript");
    fileAbort?.abort();
    const mine = (fileAbort = new AbortController());
    button("filestop").disabled = false;
    out.value = "";
    bar.removeAttribute("value");
    note.textContent = "파일을 읽는 중";
    const started = performance.now();
    try {
      await transcribeFile(stt, file, sttOptions(), ({ done, total, text }) => {
        if (mine.signal.aborted) return;
        bar.value = done / total;
        const speed = done / ((performance.now() - started) / 1000);
        note.textContent = `${done.toFixed(1)} / ${total.toFixed(1)}초 (${Math.round((done / total) * 100)}%) · 실시간의 ${speed.toFixed(1)}배`;
        out.value = text;
      }, mine.signal);
    } catch (error) {
      if (mine.signal.aborted) note.textContent = "중단했습니다.";
      else showError(error);
    } finally {
      if (fileAbort === mine) button("filestop").disabled = true;
      input("file").value = "";
    }
  };
  button("filestop").onclick = () => fileAbort?.abort();
  button("filecopy").onclick = () => void copyText($<HTMLTextAreaElement>("transcript").value, button("filecopy"));
  button("copy").onclick = () => void copyText(JSON.stringify({
    browser: navigator.userAgent, stt: sttSelect.value, llm: llmSelect.value, tts: ttsSelect.value, running: $("env").textContent,
    silenceMs: conversation.vad.silenceMs, turns, errors,
  }, null, 1), button("copy"));

  $("voicebox").hidden = !(tts instanceof IrodoriTts);
  const swap = $<HTMLSelectElement>("swap");
  swap.replaceChildren(...sets.map((s) => new Option(s.name, s.id)));
  swap.value = chosenSet()?.id ?? "";
  button("setapply").onclick = async () => {
    const set = sets.find((s) => s.id === swap.value);
    if (!set || !(tts instanceof IrodoriTts)) return;
    button("setapply").disabled = true;
    conversation.interrupt();
    try {
      await applyPreset(tts, set, (n) => ($("refstate").textContent = n));
      ttsSelect.value = `preset:${set.id}`;
      localStorage.setItem("talk:tts", ttsSelect.value);
      $("refstate").textContent = `"${set.name}" 목소리로 바꿨습니다.`;
    } catch (error) {
      $("refstate").textContent = "바꾸지 못했습니다.";
      showError(error);
    } finally {
      button("setapply").disabled = false;
    }
  };

  $("setup").hidden = true;
  $("talk").hidden = false;
  requestAnimationFrame(draw);
}

/** One row per stage: a bar and the numbers behind it. */
function draw() {
  const a = conversation.activity();
  const now = performance.now();
  const row = (name: string, ratio: number | null, text: string, on: boolean) => {
    const tr = document.querySelector<HTMLTableRowElement>(`#stages tr[data-s="${name}"]`)!;
    tr.classList.toggle("on", on);
    tr.cells[2].textContent = text;
    const bar = tr.querySelector("progress");
    if (!bar) return;
    // No value = an indeterminate bar, for work whose length is not known in advance.
    if (ratio === null) bar.removeAttribute("value");
    else bar.value = ratio;
  };

  const db = level > 0 ? Math.max(-60, 20 * Math.log10(level)) : -60;
  document.querySelector<HTMLMeterElement>("#stages meter")!.value = micOn ? db : -60;
  row("hear", 0, !micOn ? "꺼짐" : a.speechMs ? `${seconds(a.speechMs)} · ${db.toFixed(0)} dB` : `${db.toFixed(0)} dB`, state === "hearing");
  const quiet = state === "hearing" ? a.quietMs : timings.endpoint ?? 0;
  row("silence", Math.min(1, quiet / a.silenceMs), quiet ? `${Math.round(quiet)} / ${a.silenceMs} ms` : "", state === "hearing" && quiet > 0);

  const sttRunning = a.sttSince !== undefined && !a.sttDone && state === "thinking";
  row("stt", sttRunning ? null : a.sttDone ? 1 : 0,
    sttRunning ? `${Math.round(now - a.sttSince!)} ms` : timings.stt !== undefined ? `${Math.round(timings.stt)} ms` : "", sttRunning);

  const llmRunning = a.llmSince !== undefined && !a.llmDone && state !== "listening" && state !== "off";
  const speed = a.tokensPerSecond ? ` · ${a.tokensPerSecond.toFixed(1)}/s` : "";
  // chibi-llm returns its whole reply at once, so it has no token count.
  const streams = llmSelect.value.startsWith("lfm");
  const generated = streams ? `${a.tokens} 토큰${speed}` : timings.llmFirstToken !== undefined ? `${Math.round(timings.llmFirstToken)} ms` : "완료";
  row("llm", llmRunning ? null : a.llmDone ? 1 : 0,
    a.llmSince === undefined ? "" : a.tokens ? generated : llmRunning ? `${streams ? "첫 토큰 대기" : "생성 중"} ${seconds(now - a.llmSince)}` : "",
    llmRunning);

  const synthesizing = a.chunksSpoken < a.chunksQueued && (state === "thinking" || state === "speaking");
  const step = synthesizing ? a.ttsStep : undefined;
  row("tts", a.chunksQueued ? (a.chunksSpoken + (step ? step.done / step.total : 0)) / a.chunksQueued : 0,
    step ? `${a.chunksSpoken + 1}/${a.chunksQueued} · ${step.label}` : a.chunksQueued ? `${a.chunksSpoken} / ${a.chunksQueued} 문장 조각` : "",
    synthesizing);

  row("play", a.playTotal ? a.played / a.playTotal : 0,
    a.playTotal ? `${a.played.toFixed(1)} / ${a.playTotal.toFixed(1)}초` : "", a.playTotal > 0);
  requestAnimationFrame(draw);
}

button("mic").onclick = async () => {
  const mic = button("mic");
  mic.disabled = true;
  $("error").hidden = true;
  try {
    if (micOn) {
      conversation.stop();
      micOn = false;
    } else {
      await conversation.start((step) => {
        $("state").textContent =
          step === "permission" ? "1/2 마이크 권한 요청 중" : step === "device" ? "2/2 오디오 장치 여는 중" : STATES.listening;
      });
      micOn = true;
    }
    mic.textContent = micOn ? "마이크 끄기" : "마이크 켜기";
    await keepAwake(micOn);
  } catch (error) {
    conversation.stop();
    showError((error as Error).name === "NotAllowedError" ? "마이크 권한이 거부됐습니다. 주소창의 사이트 설정에서 허용해 주세요." : error);
  } finally {
    mic.disabled = false;
  }
};
button("readout").onclick = () => {
  const text = input("text").value.trim();
  if (!text) return;
  $("error").hidden = true;
  void conversation.speak(text).catch(showError);
};
button("interrupt").onclick = () => conversation.interrupt();
button("clear").onclick = () => {
  conversation.reset();
  log.replaceChildren();
  turns.length = 0;
  timings = {};
};
$("typed").onsubmit = (e) => {
  e.preventDefault();
  const text = input("text").value.trim();
  if (!text) return;
  input("text").value = "";
  $("error").hidden = true;
  void conversation.say(text).catch(showError);
};
input("silence").oninput = () => {
  conversation.vad.silenceMs = +input("silence").value;
  $("silenceOut").textContent = `${conversation.vad.silenceMs} ms`;
};
input("threshold").oninput = () => {
  conversation.vad.minRms = 10 ** (+input("threshold").value / 20);
  $("thresholdOut").textContent = `${input("threshold").value} dB`;
};
document.addEventListener("visibilitychange", () => {
  if (micOn && document.visibilityState === "visible") void keepAwake(true);
});
