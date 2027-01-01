import {
  ChibiLlm, ChibiStt, ChibiTts, Conversation, KoyoriTts, TransformersLlm, detectGpu,
  type Engine, type LlmEngine, type OnProgress, type State,
} from "../kit/index.ts";

const $ = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
const llmSelect = $<HTMLSelectElement>("llm");
const ttsSelect = $<HTMLSelectElement>("tts");
const loadButton = $<HTMLButtonElement>("load");
const micButton = $<HTMLButtonElement>("mic");
const log = $("log");
const promptBox = $<HTMLTextAreaElement>("prompt");

const asset = (path: string) => new URL(path, document.baseURI).href;
const ortBase = asset("vendor/ort/");

// Revisions are pinned so the demo does not change under your feet.
const LLMS: Record<string, () => LlmEngine | undefined> = {
  "lfm-1.2b": () => new TransformersLlm({
    model: "LiquidAI/LFM2.5-1.2B-JP-202606-ONNX", revision: "01b5a0a33d22253d5ee52b367d2375eeb113b7cd", ortBase,
  }),
  "lfm-350m": () => new TransformersLlm({
    model: "LiquidAI/LFM2.5-350M-ONNX", revision: "d11593fd9eb408e322667926656598896c2d5ff9", ortBase,
  }),
  chibi: () => new ChibiLlm(),
  none: () => undefined,
};

const ASSISTANT = "あなたは親しい話し相手です。日本語の話し言葉で、一文か二文で短く答えてください。記号、絵文字、箇条書きは使わないでください。";
const CHARACTER = "あなたは「こより」。明るくて聞き上手な女の子。タメ口で短く話す。";

const STATES: Record<State, string> = {
  off: "대기", listening: "듣는 중", hearing: "말하는 중…", thinking: "생각 중", speaking: "대답 중",
};

const params = new URLSearchParams(location.search);
for (const [select, key] of [[llmSelect, "llm"], [ttsSelect, "tts"]] as const) {
  const wanted = params.get(key) ?? localStorage.getItem(`talk:${key}`);
  if (wanted && [...select.options].some((o) => o.value === wanted)) select.value = wanted;
}

detectGpu().then(({ device, dtype }) => {
  $("gpu").textContent = device === "webgpu"
    ? `GPU 가속 사용 가능 (WebGPU, ${dtype})`
    : "WebGPU 없음 — LFM2.5는 CPU에서 매우 느립니다. 최신 Chrome을 쓰거나 chibi-llm을 고르세요.";
});

function showError(error: unknown) {
  const box = $("error");
  box.textContent = error instanceof Error ? error.message : String(error);
  box.hidden = false;
  console.error(error);
}

function bubble(kind: "user" | "assistant", text: string, partial = false) {
  let last = log.lastElementChild as HTMLElement | null;
  const reuse = last && last.classList.contains(kind) && (kind === "assistant" || last.classList.contains("partial"));
  if (!reuse) last = log.appendChild(Object.assign(document.createElement("p"), { lang: "ja" }));
  last!.className = partial ? `${kind} partial` : kind;
  last!.textContent = text;
  log.scrollTop = log.scrollHeight;
}

let conversation: Conversation;
let running = false;
let wakeLock: { release(): Promise<void> } | undefined;

async function keepAwake(on: boolean) {
  try {
    if (on) wakeLock = await (navigator as any).wakeLock?.request("screen");
    else await wakeLock?.release();
  } catch { /* not fatal */ }
}

loadButton.onclick = async () => {
  loadButton.disabled = llmSelect.disabled = ttsSelect.disabled = true;
  $("error").hidden = true;
  $("progress").hidden = false;
  localStorage.setItem("talk:llm", llmSelect.value);
  localStorage.setItem("talk:tts", ttsSelect.value);
  await navigator.storage?.persist?.();

  const stt = new ChibiStt();
  const llm = LLMS[llmSelect.value]();
  const tts = ttsSelect.value === "chibi" ? new ChibiTts() : new KoyoriTts(asset("vendor/koyori/koyori-core.js"));
  const rows = [...$("progress").children];
  const report = (i: number): OnProgress => ({ ratio, note }) => {
    const bar = rows[i].querySelector("progress")!;
    if (ratio === undefined) bar.removeAttribute("value");
    else bar.value = ratio;
    rows[i].querySelector("em")!.textContent = note;
  };
  const engines: (Engine | undefined)[] = [stt, llm, tts];
  if (!llm) report(1)({ ratio: 1, note: "사용 안 함" });
  try {
    // One at a time: kinder to a phone's memory, and errors are easier to place.
    for (const [i, engine] of engines.entries()) await engine?.load(report(i));
  } catch (error) {
    engines.forEach((e) => e?.dispose());
    loadButton.disabled = llmSelect.disabled = ttsSelect.disabled = false;
    return showError(error);
  }

  promptBox.value = llmSelect.value === "chibi" ? CHARACTER : ASSISTANT;
  conversation = new Conversation({
    stt, llm, tts,
    get systemPrompt() { return promptBox.value; },
    bargeIn: () => $<HTMLInputElement>("barge").checked,
    sttOptions: () => ({
      fillers: $<HTMLInputElement>("fillers").checked,
      words: $<HTMLInputElement>("words").value.split(/[,、]/).map((w) => w.trim()).filter(Boolean),
    }),
    events: {
      state: (s) => ($("state").textContent = STATES[s]),
      level: (v) => ($<HTMLMeterElement>("level").value = v),
      partial: (text) => bubble("user", text, true),
      user: (text) => bubble("user", text),
      reply: (text) => bubble("assistant", text),
      timings: (t) => {
        for (const dd of document.querySelectorAll<HTMLElement>("[data-t]")) {
          const ms = t[dd.dataset.t as keyof typeof t];
          dd.textContent = ms === undefined ? "–" : `${Math.round(ms)} ms`;
        }
      },
      error: showError,
    },
  });
  $("setup").hidden = true;
  $("talk").hidden = false;
};

micButton.onclick = async () => {
  micButton.disabled = true;
  try {
    if (running) conversation.stop();
    else await conversation.start();
    running = !running;
    micButton.textContent = running ? "⏹ 대화 끝내기" : "🎙 대화 시작";
    await keepAwake(running);
  } catch (error) {
    conversation.stop();
    showError(error);
  } finally {
    micButton.disabled = false;
  }
};
$("interrupt").onclick = () => conversation.interrupt();
$("clear").onclick = () => {
  conversation.reset();
  log.replaceChildren();
};
$("typed").onsubmit = (e) => {
  e.preventDefault();
  const input = $<HTMLInputElement>("text");
  const text = input.value.trim();
  if (!text) return;
  input.value = "";
  void conversation.say(text).catch(showError);
};
$<HTMLInputElement>("silence").oninput = (e) => {
  conversation.vad.silenceMs = +(e.target as HTMLInputElement).value;
  $("silenceOut").textContent = `${conversation.vad.silenceMs} ms`;
};
$<HTMLInputElement>("threshold").oninput = (e) => {
  conversation.vad.minRms = +(e.target as HTMLInputElement).value;
};
document.addEventListener("visibilitychange", () => {
  if (running && document.visibilityState === "visible") void keepAwake(true);
});
